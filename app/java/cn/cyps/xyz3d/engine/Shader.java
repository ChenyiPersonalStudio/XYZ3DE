package cn.cyps.xyz3d.engine;

import android.opengl.GLES30;

import java.util.HashMap;
import java.util.Map;

/**
 * 着色器程序封装：编译 → 链接 → 缓存 uniform 位置。
 *
 * 为什么要有这一层：手写 glGetUniformLocation 每帧调用是纯浪费，
 * 而且编译失败时如果不看日志，屏幕上只会一片黑，非常难查。
 * 这里失败会抛异常并带上驱动返回的日志，直接定位到第几行。
 */
public final class Shader {
    private final int program;
    private final Map<String, Integer> uniformCache = new HashMap<String, Integer>();

    public Shader(String name, String vertexSource, String fragmentSource) {
        int vs = compile(GLES30.GL_VERTEX_SHADER, vertexSource, name + " / vertex");
        int fs = compile(GLES30.GL_FRAGMENT_SHADER, fragmentSource, name + " / fragment");

        program = GLES30.glCreateProgram();
        GLES30.glAttachShader(program, vs);
        GLES30.glAttachShader(program, fs);
        GLES30.glLinkProgram(program);

        int[] status = new int[1];
        GLES30.glGetProgramiv(program, GLES30.GL_LINK_STATUS, status, 0);
        if (status[0] == 0) {
            String log = GLES30.glGetProgramInfoLog(program);
            GLES30.glDeleteProgram(program);
            throw new RuntimeException("着色器链接失败 [" + name + "]: " + log);
        }
        // 链接完成后 shader 对象就可以删了，程序已经持有编译结果
        GLES30.glDeleteShader(vs);
        GLES30.glDeleteShader(fs);
    }

    private static int compile(int type, String source, String label) {
        int shader = GLES30.glCreateShader(type);
        GLES30.glShaderSource(shader, source);
        GLES30.glCompileShader(shader);

        int[] status = new int[1];
        GLES30.glGetShaderiv(shader, GLES30.GL_COMPILE_STATUS, status, 0);
        if (status[0] == 0) {
            String log = GLES30.glGetShaderInfoLog(shader);
            GLES30.glDeleteShader(shader);
            throw new RuntimeException("着色器编译失败 [" + label + "]:\n" + log);
        }
        return shader;
    }

    public void use() {
        GLES30.glUseProgram(program);
    }

    private int location(String name) {
        Integer cached = uniformCache.get(name);
        if (cached != null) return cached;
        int loc = GLES30.glGetUniformLocation(program, name);
        uniformCache.put(name, Integer.valueOf(loc));
        return loc;
    }

    public void setMat4(String name, Mat4 m) {
        GLES30.glUniformMatrix4fv(location(name), 1, false, m.m, 0);
    }

    public void setVec3(String name, Vec3 v) {
        GLES30.glUniform3f(location(name), v.x, v.y, v.z);
    }

    /** 直接给三个分量，省一次 Vec3 分配（后处理里偶发逐帧调用） */
    public void setVec3(String name, float x, float y, float z) {
        GLES30.glUniform3f(location(name), x, y, z);
    }

    public void setVec4(String name, float r, float g, float b, float a) {
        GLES30.glUniform4f(location(name), r, g, b, a);
    }

    public void setFloat(String name, float v) {
        GLES30.glUniform1f(location(name), v);
    }

    public void setInt(String name, int v) {
        GLES30.glUniform1i(location(name), v);
    }
}
