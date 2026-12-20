package cn.cyps.xyz3d.io;

import java.util.ArrayList;
import java.util.HashMap;

/**
 * 迷你 JSON 解析器：只服务 GLB 文件里的 glTF JSON chunk。
 *
 * 为什么自己写：org.json 是 Android 自带的，桌面 JVM 测试环境里没有；
 * 契约又要求 io 包不能 import android.*，所以不能依赖它。glTF 的 JSON 都是
 * 导出器机器生成的规整内容，一个递归下降解析器足够，也不必引第三方库。
 *
 * 解析结果是只读树：数组用 at(i)，对象用 get(key)。取错类型或下标越界都抛
 * IllegalArgumentException（中文 message），上层直接当"模型文件损坏"报给用户。
 */
public final class Json {

    /** JSON 值的类型标签 */
    public static final int TYPE_OBJECT = 0;
    public static final int TYPE_ARRAY = 1;
    public static final int TYPE_STRING = 2;
    public static final int TYPE_NUMBER = 3;
    public static final int TYPE_BOOLEAN = 4;
    public static final int TYPE_NULL = 5;

    /** 嵌套深度上限：坏文件塞一万层数组时直接报错，别把调用栈撑爆 */
    private static final int MAX_DEPTH = 128;

    private final int type;
    private final ArrayList<Json> items;          // TYPE_ARRAY 的元素，其它类型为 null
    private final HashMap<String, Json> members;  // TYPE_OBJECT 的成员，其它类型为 null
    private final String text;                    // TYPE_STRING 的值
    private final double number;                  // TYPE_NUMBER 的值
    private final boolean bool;                   // TYPE_BOOLEAN 的值

    private Json(int type, ArrayList<Json> items, HashMap<String, Json> members,
                 String text, double number, boolean bool) {
        this.type = type;
        this.items = items;
        this.members = members;
        this.text = text;
        this.number = number;
        this.bool = bool;
    }

    /* ---------------------------------------------------------------- 解析 */

    /**
     * 解析一段 JSON 文本。允许首尾空白（GLB 的 JSON 块用空格补齐到 4 字节对齐）。
     * 格式不对抛 IllegalArgumentException，message 里带出错位置，方便定位坏文件。
     */
    public static Json parse(String source) {
        if (source == null) throw new IllegalArgumentException("JSON 是空的，没有内容可解析");
        String s = source;
        if (s.length() > 0 && s.charAt(0) == '\uFEFF') s = s.substring(1); // 容忍 UTF-8 BOM
        // 个别导出器会拿 \0 补齐 JSON 块，一并去掉；空格/换行交给解析器跳过
        int end = s.length();
        while (end > 0 && s.charAt(end - 1) == 0) end--;
        if (end != s.length()) s = s.substring(0, end);
        return new Parser(s).parseDocument();
    }

    /* ---------------------------------------------------------------- 取值 */

    public int type() { return type; }

    public boolean isObject() { return type == TYPE_OBJECT; }

    public boolean isArray() { return type == TYPE_ARRAY; }

    public boolean isString() { return type == TYPE_STRING; }

    public boolean isNumber() { return type == TYPE_NUMBER; }

    public boolean isNull() { return type == TYPE_NULL; }

    /** 数组的元素个数（对象返回成员个数）。其它类型没有长度，直接报错。 */
    public int length() {
        if (items != null) return items.size();
        if (members != null) return members.size();
        throw new IllegalArgumentException("JSON 值不是数组或对象，没有长度");
    }

    /** 取数组第 index 个元素。 */
    public Json at(int index) {
        if (items == null) throw new IllegalArgumentException("JSON 值不是数组，不能按下标取");
        if (index < 0 || index >= items.size()) {
            throw new IllegalArgumentException("JSON 数组下标越界：" + index + "（共有 " + items.size() + " 个元素）");
        }
        return items.get(index);
    }

    /** 取对象的成员；键不存在返回 null（glTF 里很多字段是可选的）。 */
    public Json get(String key) {
        if (members == null || key == null) return null;
        return members.get(key);
    }

    public boolean has(String key) { return get(key) != null; }

    public String asString() {
        if (type != TYPE_STRING) throw new IllegalArgumentException("JSON 值不是字符串");
        return text;
    }

    public double asDouble() {
        if (type != TYPE_NUMBER) throw new IllegalArgumentException("JSON 值不是数字");
        return number;
    }

    public int asInt() {
        double d = asDouble();
        if (d != Math.floor(d) || d < Integer.MIN_VALUE || d > Integer.MAX_VALUE) {
            throw new IllegalArgumentException("JSON 里的数字不是合法整数：" + d);
        }
        return (int) d;
    }

    public boolean asBoolean() {
        if (type != TYPE_BOOLEAN) throw new IllegalArgumentException("JSON 值不是布尔值");
        return bool;
    }

    /** 可选整数字段：缺省返回 def；存在但不是整数就报错（glTF 字段类型写错说明文件坏了）。 */
    public int optInt(String key, int def) {
        Json value = get(key);
        if (value == null) return def;
        return value.asInt();
    }

    /** 可选字符串字段：缺省返回 def。 */
    public String optString(String key, String def) {
        Json value = get(key);
        if (value == null) return def;
        return value.asString();
    }

    /* ------------------------------------------------------------ 构造入口 */

    private static Json object(HashMap<String, Json> members) {
        return new Json(TYPE_OBJECT, null, members, null, 0, false);
    }

    private static Json array(ArrayList<Json> items) {
        return new Json(TYPE_ARRAY, items, null, null, 0, false);
    }

    private static Json string(String value) {
        return new Json(TYPE_STRING, null, null, value, 0, false);
    }

    private static Json number(double value) {
        return new Json(TYPE_NUMBER, null, null, null, value, false);
    }

    private static Json bool(boolean value) {
        return new Json(TYPE_BOOLEAN, null, null, null, 0, value);
    }

    private static Json nullValue() {
        return new Json(TYPE_NULL, null, null, null, 0, false);
    }

    /* ---------------------------------------------------------------- 解析器 */

    /** 递归下降解析器。只读源字符串，不生成中间 token，够快也够简单。 */
    private static final class Parser {
        private final String s;
        private int i;
        private int depth;

        Parser(String s) {
            this.s = s;
        }

        Json parseDocument() {
            skipWhitespace();
            if (i >= s.length()) throw error("内容为空");
            Json value = parseValue();
            skipWhitespace();
            if (i < s.length()) throw error("后面还有多余内容");
            return value;
        }

        private Json parseValue() {
            skipWhitespace();
            if (i >= s.length()) throw error("意外结束，还缺一个值");
            char c = s.charAt(i);
            if (c == '{') return parseObject();
            if (c == '[') return parseArray();
            if (c == '"') return string(parseString());
            if (c == 't') { expectWord("true"); return bool(true); }
            if (c == 'f') { expectWord("false"); return bool(false); }
            if (c == 'n') { expectWord("null"); return nullValue(); }
            if (c == '-' || (c >= '0' && c <= '9')) return number(parseNumber());
            throw error("不认识的字符 '" + c + "'");
        }

        private Json parseObject() {
            depth++;
            if (depth > MAX_DEPTH) throw error("对象嵌套太深");
            i++; // 跳过 '{'
            HashMap<String, Json> members = new HashMap<String, Json>();
            skipWhitespace();
            if (peek() == '}') {
                i++;
                depth--;
                return object(members);
            }
            while (true) {
                skipWhitespace();
                if (peek() != '"') throw error("对象的键必须是字符串");
                String key = parseString();
                skipWhitespace();
                if (peek() != ':') throw error("键后面缺少冒号");
                i++;
                Json value = parseValue();
                members.put(key, value);
                skipWhitespace();
                char c = next();
                if (c == '}') break;
                if (c != ',') throw error("对象里缺少逗号或右花括号");
            }
            depth--;
            return object(members);
        }

        private Json parseArray() {
            depth++;
            if (depth > MAX_DEPTH) throw error("数组嵌套太深");
            i++; // 跳过 '['
            ArrayList<Json> items = new ArrayList<Json>();
            skipWhitespace();
            if (peek() == ']') {
                i++;
                depth--;
                return array(items);
            }
            while (true) {
                items.add(parseValue());
                skipWhitespace();
                char c = next();
                if (c == ']') break;
                if (c != ',') throw error("数组里缺少逗号或右方括号");
            }
            depth--;
            return array(items);
        }

        private String parseString() {
            i++; // 跳过开引号
            StringBuilder sb = new StringBuilder();
            while (true) {
                if (i >= s.length()) throw error("字符串没有结束引号");
                char c = s.charAt(i++);
                if (c == '"') return sb.toString();
                if (c != '\\') {
                    if (c < 0x20) throw error("字符串里有未转义的控制字符");
                    sb.append(c);
                    continue;
                }
                if (i >= s.length()) throw error("转义字符不完整");
                char esc = s.charAt(i++);
                if (esc == '"') sb.append('"');
                else if (esc == '\\') sb.append('\\');
                else if (esc == '/') sb.append('/');
                else if (esc == 'b') sb.append('\b');
                else if (esc == 'f') sb.append('\f');
                else if (esc == 'n') sb.append('\n');
                else if (esc == 'r') sb.append('\r');
                else if (esc == 't') sb.append('\t');
                else if (esc == 'u') {
                    if (i + 4 > s.length()) throw error("\\u 转义不完整");
                    int value = 0;
                    for (int k = 0; k < 4; k++) {
                        int digit = hexValue(s.charAt(i + k));
                        if (digit < 0) throw error("\\u 后面不是十六进制数");
                        value = (value << 4) | digit;
                    }
                    i += 4;
                    sb.append((char) value);
                } else {
                    throw error("不认识的转义字符 \\" + esc);
                }
            }
        }

        private double parseNumber() {
            int start = i;
            if (peek() == '-') i++;
            while (isDigit(peek())) i++;
            if (peek() == '.') {
                i++;
                while (isDigit(peek())) i++;
            }
            if (peek() == 'e' || peek() == 'E') {
                i++;
                if (peek() == '+' || peek() == '-') i++;
                while (isDigit(peek())) i++;
            }
            String literal = s.substring(start, i);
            try {
                return Double.parseDouble(literal);
            } catch (NumberFormatException e) {
                throw error("数字格式不对：" + literal);
            }
        }

        private void expectWord(String word) {
            if (!s.startsWith(word, i)) throw error("这里应该是 " + word);
            i += word.length();
        }

        private void skipWhitespace() {
            while (i < s.length()) {
                char c = s.charAt(i);
                if (c == ' ' || c == '\t' || c == '\n' || c == '\r') i++;
                else break;
            }
        }

        /** 看一眼当前字符；已到结尾时返回 0（不会和合法 JSON 字符冲突）。 */
        private char peek() {
            if (i >= s.length()) return 0;
            return s.charAt(i);
        }

        private char next() {
            if (i >= s.length()) throw error("意外结束");
            return s.charAt(i++);
        }

        private static boolean isDigit(char c) {
            return c >= '0' && c <= '9';
        }

        private static int hexValue(char c) {
            if (c >= '0' && c <= '9') return c - '0';
            if (c >= 'a' && c <= 'f') return c - 'a' + 10;
            if (c >= 'A' && c <= 'F') return c - 'A' + 10;
            return -1;
        }

        private IllegalArgumentException error(String message) {
            return new IllegalArgumentException("JSON 格式错误（第 " + (i + 1) + " 个字符）：" + message);
        }
    }
}
