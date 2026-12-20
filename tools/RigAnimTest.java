import cn.cyps.xyz3d.editor.AnimTrack;
import cn.cyps.xyz3d.editor.BoneTrack;
import cn.cyps.xyz3d.editor.RigAnim;
import cn.cyps.xyz3d.editor.Skeleton;
import cn.cyps.xyz3d.engine.MeshData;
import cn.cyps.xyz3d.engine.Vec3;

/**
 * BoneTrack / RigAnim 的纯 JVM 测试（v0.14.0 骨骼轨道内核前置）。
 *
 * 重点：
 * 1) BoneTrack 的增删改查基础；
 * 2) putKey 乱序 / 同刻覆盖 / 近刻容差 / t 夹取 / rot 复制与 null 兜底；
 * 3) 固定键集手算采样（三档 ease、段间用前一个键 ease、恰在键上取键值、首尾夹取、单键）；
 * 4) 与 AnimTrack 对拍：固定键集 + 确定性伪随机键集 + 探测点 + putKey/removeKeyAt 返回值 +
 *    nearestKeyTime + applyEase 全表，采样旋转分量逐位一致（Float.floatToIntBits）；
 * 5) nearestKeyTime；6) removeKeyAt 容差与清空复用；7) BoneTrack.copy 深拷贝隔离；
 * 8) RigAnim：ensure/get/putKey/removeKey/sample/isEmpty/clear 与下标对齐；
 * 9) RigAnim.copy 深拷贝隔离（null 位置/空轨道保留）；
 * 10) 与 Skeleton 集成：RigAnim 采样 → poseRot → 蒙皮，切换轨道时 resetPose 不残留，Skeleton.copy 独立。
 *
 * 逐条打印 PASS/FAIL，末尾打印合计；有失败就 exit(1)。
 */
public final class RigAnimTest {

    private static int passed = 0;
    private static int failed = 0;

    /** 采样 / 最近键对拍用的探测时间：覆盖负值、0 附近、键上、键±容差、段中、键后、NaN、±Inf。 */
    private static final float[] PROBES = {
            -100f, -5f, -1f, -0.5f, -0.001f, -0.0001f, 0f, 0.0001f, 0.0005f, 0.001f,
            0.25f, 0.5f, 0.999f, 1f, 1.0005f, 1.001f, 1.25f, 1.5f, 1.999f, 2f, 2.0005f,
            2.25f, 2.5f, 3f, 3.5f, 4f, 5f, 100f,
            Float.NaN, Float.POSITIVE_INFINITY, Float.NEGATIVE_INFINITY,
    };

    public static void main(String[] args) {
        System.out.println("== XYZ 3D ENGINE · rig-anim 测试 ==");
        try { testEmptyAndBasics(); } catch (Throwable t) { failGroup("第 1 组 空轨道与基础", t); }
        try { testPutKey(); } catch (Throwable t) { failGroup("第 2 组 putKey", t); }
        try { testFixedSamples(); } catch (Throwable t) { failGroup("第 3 组 固定键集手算采样", t); }
        try { testAnimTrackParity(); } catch (Throwable t) { failGroup("第 4 组 与 AnimTrack 对拍", t); }
        try { testNearest(); } catch (Throwable t) { failGroup("第 5 组 nearestKeyTime", t); }
        try { testRemoveAndReuse(); } catch (Throwable t) { failGroup("第 6 组 removeKeyAt / clear 复用", t); }
        try { testBoneTrackCopy(); } catch (Throwable t) { failGroup("第 7 组 BoneTrack.copy", t); }
        try { testRigAnimBasics(); } catch (Throwable t) { failGroup("第 8 组 RigAnim 基础", t); }
        try { testRigAnimCopy(); } catch (Throwable t) { failGroup("第 9 组 RigAnim.copy", t); }
        try { testSkeletonIntegration(); } catch (Throwable t) { failGroup("第 10 组 Skeleton 集成", t); }
        System.out.println();
        // 用"合计:"开头，避免 run_tests.sh 的 ^PASS 计数把汇总行也算成一条断言
        System.out.println("合计: PASS " + passed + " / FAIL " + failed);
        if (failed > 0) System.exit(1);
    }

    /* ------------------------------------------------------------ 第 1 组 */

    private static void testEmptyAndBasics() {
        BoneTrack empty = new BoneTrack();
        check("1 空轨道：isEmpty=true、size=0、sample(0)/sample(-1)/sample(NaN)=null、nearest=NaN、remove 返回 false",
                empty.isEmpty() && empty.size() == 0
                        && empty.sample(0f) == null && empty.sample(-1f) == null && empty.sample(Float.NaN) == null
                        && Float.isNaN(empty.nearestKeyTime(0f)) && !empty.removeKeyAt(0f));
        empty.clear();
        check("1 空轨道 clear：不崩、仍为空", empty.isEmpty() && empty.size() == 0 && empty.sample(0f) == null);
        boolean added = !empty.putKey(0f, v(0f, 0f, 0f), AnimTrack.EASE_LINEAR);
        check("1 空轨道 putKey 新增：返回 false、size=1、isEmpty=false、nearest(0)=0", added && empty.size() == 1 && !empty.isEmpty() && empty.nearestKeyTime(0f) == 0f);
    }

    /* ------------------------------------------------------------ 第 2 组 */

    private static void testPutKey() {
        BoneTrack tr = new BoneTrack();
        check("2 乱序 putKey(2/0/1) 都是新增（false），size=3 且按 t 升序 0,1,2",
                !put(tr, 2f, 20f, 0f, 0f, AnimTrack.EASE_LINEAR)
                        && !put(tr, 0f, 0f, 0f, 0f, AnimTrack.EASE_LINEAR)
                        && !put(tr, 1f, 10f, 0f, 0f, AnimTrack.EASE_LINEAR)
                        && tr.size() == 3 && times(tr, new float[] {0f, 1f, 2f}));
        check("2 插入中间的 1.5：新增 false、顺序 0,1,1.5,2、值完整保存",
                !put(tr, 1.5f, 15f, 0f, 0f, AnimTrack.EASE_LINEAR)
                        && times(tr, new float[] {0f, 1f, 1.5f, 2f})
                        && nearV(tr.keys.get(2).rot, 15f, 0f, 0f, 0f)
                        && tr.keys.get(2).ease == AnimTrack.EASE_LINEAR);
        check("2 同刻覆盖 t=1.5：返回 true、size 仍 4、t/rot/ease 全换成新值",
                put(tr, 1.5f, 100f, 2f, 3f, AnimTrack.EASE_STEP) && tr.size() == 4
                        && tr.keys.get(2).t == 1.5f && nearV(tr.keys.get(2).rot, 100f, 2f, 3f, 0f)
                        && tr.keys.get(2).ease == AnimTrack.EASE_STEP);
        check("2 近刻覆盖 |Δt|=0.0005 < 1e-3：返回 true、size 仍 4、t 更新为 1.5005、仍升序",
                put(tr, 1.5005f, 7f, 8f, 9f, AnimTrack.EASE_SMOOTH) && tr.size() == 4
                        && times(tr, new float[] {0f, 1f, 1.5005f, 2f})
                        && nearV(tr.keys.get(2).rot, 7f, 8f, 9f, 0f)
                        && tr.keys.get(2).ease == AnimTrack.EASE_SMOOTH);
        check("2 Δt=0.5 是新增（false）：size=5，顺序 0,1,1.5005,2,2.5",
                !put(tr, 2.5f, 25f, 0f, 0f, AnimTrack.EASE_LINEAR) && tr.size() == 5
                        && times(tr, new float[] {0f, 1f, 1.5005f, 2f, 2.5f}));

        BoneTrack clamp = new BoneTrack();
        boolean c1 = clamp.putKey(-1f, v(1f, 1f, 1f), AnimTrack.EASE_LINEAR);       // 夹到 0 → 新增
        boolean c2 = clamp.putKey(-5f, v(2f, 2f, 2f), AnimTrack.EASE_LINEAR);       // 夹到 0 → 覆盖
        boolean c3 = clamp.putKey(Float.NaN, v(3f, 3f, 3f), AnimTrack.EASE_LINEAR); // 夹到 0 → 覆盖
        boolean c4 = clamp.putKey(Float.NEGATIVE_INFINITY, v(4f, 4f, 4f), AnimTrack.EASE_LINEAR); // 夹到 0 → 覆盖
        check("2 t 夹取：-1 / -5 / NaN / -Inf 全部夹到 0（首次新增 false、之后覆盖 true）；size 恒 1、取最后一次值",
                !c1 && c2 && c3 && c4 && clamp.size() == 1
                        && clamp.keys.get(0).t == 0f && nearV(clamp.keys.get(0).rot, 4f, 4f, 4f, 0f));

        Vec3 src = v(1f, 2f, 3f);
        BoneTrack cp = new BoneTrack();
        cp.putKey(0f, src, AnimTrack.EASE_LINEAR);
        cp.putKey(1f, null, AnimTrack.EASE_LINEAR);
        check("2 rot 复制：键存新 Vec3（不与入参共享）；rot=null 存零向量（非 null）",
                cp.keys.get(0).rot != src && nearV(cp.keys.get(0).rot, 1f, 2f, 3f, 0f)
                        && cp.keys.get(1).rot != null && nearV(cp.keys.get(1).rot, 0f, 0f, 0f, 0f));
        cp.keys.get(0).rot = null; // 手动损坏键
        check("2 键的 rot 被外部改成 null：采样兜底为零向量，不崩",
                nearV(cp.sample(0f), 0f, 0f, 0f, 0f) && nearV(cp.sample(0.5f), 0f, 0f, 0f, 0f));

        BoneTrack inf = new BoneTrack();
        inf.putKey(0f, v(0f, 0f, 0f), AnimTrack.EASE_LINEAR);
        boolean infAdd = inf.putKey(Float.POSITIVE_INFINITY, v(9f, 9f, 9f), AnimTrack.EASE_LINEAR);
        check("2 +Inf 键：作为末键插入（false）、size=2；sample(+Inf) 取末键 (9,9,9)",
                !infAdd && inf.size() == 2 && nearV(inf.sample(Float.POSITIVE_INFINITY), 9f, 9f, 9f, 0f));
    }

    /* ------------------------------------------------------------ 第 3 组 */

    private static void testFixedSamples() {
        // k0 t=0 (0,0,0) SMOOTH → k1 t=1 (10,0,0) STEP → k2 t=2 (20,0,0) LINEAR → k3 t=4 (40,10,-20)
        BoneTrack tr = new BoneTrack();
        tr.putKey(0f, v(0f, 0f, 0f), AnimTrack.EASE_SMOOTH);
        tr.putKey(1f, v(10f, 0f, 0f), AnimTrack.EASE_STEP);
        tr.putKey(2f, v(20f, 0f, 0f), AnimTrack.EASE_LINEAR);
        tr.putKey(4f, v(40f, 10f, -20f), AnimTrack.EASE_STEP);

        check("3 首键前/首键：sample(-5)/(0)/(NaN)/(-Inf) 全取首键 (0,0,0)",
                nearV(tr.sample(-5f), 0f, 0f, 0f, 0f) && nearV(tr.sample(0f), 0f, 0f, 0f, 0f)
                        && nearV(tr.sample(Float.NaN), 0f, 0f, 0f, 0f)
                        && nearV(tr.sample(Float.NEGATIVE_INFINITY), 0f, 0f, 0f, 0f));

        // SMOOTH 段 [0,1]：u'=u*u*(3-2u)
        check("3 SMOOTH 段 [0,1]：0.25→(1.5625,0,0)、0.5→(5,0,0)、0.75→(8.4375,0,0)",
                nearV(tr.sample(0.25f), 1.5625f, 0f, 0f, 0f)
                        && nearV(tr.sample(0.5f), 5f, 0f, 0f, 0f)
                        && nearV(tr.sample(0.75f), 8.4375f, 0f, 0f, 0f));

        check("3 恰在键上取键值：sample(1)=(10,0,0)、sample(2)=(20,0,0)、sample(4)=(40,10,-20)",
                nearV(tr.sample(1f), 10f, 0f, 0f, 0f)
                        && nearV(tr.sample(2f), 20f, 0f, 0f, 0f)
                        && nearV(tr.sample(4f), 40f, 10f, -20f, 0f));

        check("3 STEP 段 [1,2]：1.0 / 1.5 / 1.999 都取键1值 (10,0,0)",
                nearV(tr.sample(1f), 10f, 0f, 0f, 0f) && nearV(tr.sample(1.5f), 10f, 0f, 0f, 0f)
                        && nearV(tr.sample(1.999f), 10f, 0f, 0f, 0f));

        check("3 LINEAR 段 [2,4]：3.0→(30,5,-10)、3.5→(35,7.5,-15)",
                nearV(tr.sample(3f), 30f, 5f, -10f, 0f) && nearV(tr.sample(3.5f), 35f, 7.5f, -15f, 0f));

        check("3 末键后：4 / 100 / +Inf 取末键 (40,10,-20)",
                nearV(tr.sample(4f), 40f, 10f, -20f, 0f) && nearV(tr.sample(100f), 40f, 10f, -20f, 0f)
                        && nearV(tr.sample(Float.POSITIVE_INFINITY), 40f, 10f, -20f, 0f));

        // 段间用前一个键的 ease：k0 LINEAR、k1 SMOOTH、k2 STEP
        BoneTrack perKey = new BoneTrack();
        perKey.putKey(0f, v(0f, 0f, 0f), AnimTrack.EASE_LINEAR);
        perKey.putKey(2f, v(10f, 0f, 0f), AnimTrack.EASE_SMOOTH);
        perKey.putKey(3f, v(20f, 0f, 0f), AnimTrack.EASE_STEP);
        check("3 段间用前一个键 ease：[0,2] 走键0 LINEAR（t=1→(5,0,0)）；[2,3] 走键1 SMOOTH（t=2.25→11.5625、2.5→15、2.75→18.4375）；恰在 2/3 取键值",
                nearV(perKey.sample(1f), 5f, 0f, 0f, 0f)
                        && nearV(perKey.sample(2.25f), 11.5625f, 0f, 0f, 0f)
                        && nearV(perKey.sample(2.5f), 15f, 0f, 0f, 0f)
                        && nearV(perKey.sample(2.75f), 18.4375f, 0f, 0f, 0f)
                        && nearV(perKey.sample(2f), 10f, 0f, 0f, 0f)
                        && nearV(perKey.sample(3f), 20f, 0f, 0f, 0f));

        BoneTrack single = new BoneTrack();
        single.putKey(1f, v(1f, 2f, 3f), AnimTrack.EASE_SMOOTH);
        Vec3 a = single.sample(1f);
        Vec3 b = single.sample(1f);
        boolean fresh = a != null && b != null && a != b;
        check("3 单键轨道：首键前 / 键上 / 键后 / NaN 都取该键 (1,2,3)；每次采样返回新 Vec3",
                fresh && nearV(single.sample(-5f), 1f, 2f, 3f, 0f) && nearV(single.sample(0f), 1f, 2f, 3f, 0f)
                        && nearV(single.sample(1f), 1f, 2f, 3f, 0f) && nearV(single.sample(5f), 1f, 2f, 3f, 0f)
                        && nearV(single.sample(Float.NaN), 1f, 2f, 3f, 0f));
    }

    /* ------------------------------------------------------------ 第 4 组 */

    private static void testAnimTrackParity() {
        // 固定键集 A：三档 ease 混用
        Both both = new Both();
        boolean okA = putBoth(both, 0f, v(0f, 0f, 0f), AnimTrack.EASE_LINEAR)
                && putBoth(both, 1f, v(10f, 20f, 30f), AnimTrack.EASE_SMOOTH)
                && putBoth(both, 2f, v(20f, 0f, -10f), AnimTrack.EASE_STEP)
                && putBoth(both, 4f, v(-5f, 15f, 25f), AnimTrack.EASE_LINEAR)
                && parity(both.a, both.b, PROBES);
        check("4 固定键集 A（三档 ease 混用）对拍：putKey 返回值、keys(t/ease/rot)、nearest、全部探测点 sample 旋转分量逐位一致", okA);

        // 固定键集 B：乱序 + 同刻覆盖 + 近刻覆盖 + 贴 0 覆盖 + 末键覆盖
        Both setB = new Both();
        boolean okB = putBoth(setB, 3f, v(3f, 0f, 0f), AnimTrack.EASE_STEP)
                && putBoth(setB, 0f, v(0f, 0f, 0f), AnimTrack.EASE_LINEAR)
                && putBoth(setB, 2f, v(2f, 2f, 2f), AnimTrack.EASE_SMOOTH)
                && putBoth(setB, 1.5f, v(15f, 15f, 15f), AnimTrack.EASE_STEP)
                && putBoth(setB, 1.5f, v(99f, 98f, 97f), AnimTrack.EASE_LINEAR)       // 同刻覆盖
                && putBoth(setB, 2.0005f, v(77f, 77f, 77f), AnimTrack.EASE_SMOOTH)    // 近刻覆盖
                && putBoth(setB, 0.0009f, v(1f, 1f, 1f), AnimTrack.EASE_LINEAR)       // 贴 0 覆盖
                && putBoth(setB, 5f, v(5f, 5f, 5f), AnimTrack.EASE_STEP)
                && putBoth(setB, 5.0004f, v(6f, 6f, 6f), AnimTrack.EASE_SMOOTH)       // 覆盖末键
                && parity(setB.a, setB.b, PROBES);
        check("4 固定键集 B（乱序插入 + 同刻/近刻/贴 0/末键覆盖）对拍一致", okB);

        // 固定键集 C：单键；D：空轨道；E：键间步进不等距 + STEP 打头
        Both single = new Both();
        boolean okC = putBoth(single, 1f, v(1f, 2f, 3f), AnimTrack.EASE_SMOOTH) && parity(single.a, single.b, PROBES);
        check("4 固定键集 C（单键）对拍一致", okC);

        Both none = new Both();
        check("4 固定键集 D（空轨道）对拍：sample 均 null、nearest 均 NaN", parity(none.a, none.b, PROBES));

        Both stepFirst = new Both();
        boolean okE = putBoth(stepFirst, 0.5f, v(1f, -2f, 3f), AnimTrack.EASE_STEP)
                && putBoth(stepFirst, 0.75f, v(4f, 5f, -6f), AnimTrack.EASE_SMOOTH)
                && putBoth(stepFirst, 1.9f, v(-7f, 8f, 9f), AnimTrack.EASE_LINEAR)
                && putBoth(stepFirst, 3.3f, v(10f, -11f, 12f), AnimTrack.EASE_STEP)
                && parity(stepFirst.a, stepFirst.b, PROBES);
        check("4 固定键集 E（0.5 起键 + STEP 打头 + 不等距键）对拍一致", okE);

        // 确定性伪随机 24 键（含未知 ease=7）+ 400 个随机探测点
        Both rnd = new Both();
        long st = 0x5EED1234L;
        boolean okR = true;
        for (int i = 0; i < 24; i++) {
            st = mix(st);
            float t = unit(st) * 8f;
            st = mix(st);
            float rx = (unit(st) - 0.5f) * 200f;
            st = mix(st);
            float ry = (unit(st) - 0.5f) * 200f;
            st = mix(st);
            float rz = (unit(st) - 0.5f) * 200f;
            st = mix(st);
            int ease = (int) ((st >>> 60) & 3L);
            if (ease == 3) ease = 7; // 未知 ease 按线性
            okR &= putBoth(rnd, t, v(rx, ry, rz), ease);
        }
        okR &= parity(rnd.a, rnd.b, PROBES);
        for (int i = 0; i < 400 && okR; i++) {
            st = mix(st);
            float t = unit(st) * 12f - 2f;
            if (!sampleParity(rnd.a, rnd.b, t) || !nearestParity(rnd.a, rnd.b, t)) okR = false;
        }
        check("4 确定性伪随机 24 键（含未知 ease=7）+ 400 个随机探测点对拍：keys/nearest/sample 逐位一致", okR);

        boolean okR2 = true;
        for (int i = 0; i < 8; i++) {
            st = mix(st);
            float rt = unit(st) * 8f;
            okR2 &= removeBoth(rnd, rt);
        }
        okR2 &= parity(rnd.a, rnd.b, PROBES);
        check("4 随机键集上再随机删 8 次后对拍一致（removeKeyAt 返回值 + 剩余键 + sample/nearest）", okR2);

        // 删除对拍：容差命中 / 未命中 / 重复删 / NaN / +Inf
        Both del = new Both();
        boolean okD = true;
        for (int i = 0; i < 10; i++) {
            okD &= putBoth(del, i, v(i, -i, i * 2f), i % 3);
        }
        float[] removeTs = {0f, 3.0004f, 5f, 9.999f, Float.NaN, Float.POSITIVE_INFINITY, 5f, 1f};
        for (int i = 0; i < removeTs.length; i++) {
            okD &= removeBoth(del, removeTs[i]);
        }
        okD &= parity(del.a, del.b, PROBES);
        check("4 删除对拍：容差命中/未命中/重复删/NaN/+Inf 的 removeKeyAt 返回值与删除后的 keys/sample/nearest 全部一致", okD);

        // applyEase 全表对拍
        int[] eases = {AnimTrack.EASE_LINEAR, AnimTrack.EASE_SMOOTH, AnimTrack.EASE_STEP,
                -1, 0, 1, 2, 3, 7, Integer.MIN_VALUE, Integer.MAX_VALUE};
        float[] us = {Float.NaN, Float.NEGATIVE_INFINITY, -2f, -0.5f, -0f, 0f, 1e-7f, 0.1f, 0.25f, 0.5f,
                0.75f, 0.9f, 0.999999f, 1f, 1.0001f, 2f, Float.POSITIVE_INFINITY};
        boolean okEase = true;
        for (int ei = 0; ei < eases.length; ei++) {
            for (int ui = 0; ui < us.length; ui++) {
                int e = eases[ei];
                float u = us[ui];
                okEase &= Float.floatToIntBits(BoneTrack.applyEase(e, u)) == Float.floatToIntBits(AnimTrack.applyEase(e, u));
            }
        }
        check("4 applyEase 对拍（三档 ease + 未知/负数 ease × 越界/NaN/±Inf 全表）：BoneTrack.applyEase 与 AnimTrack.applyEase 逐位一致", okEase);

        check("4 applyEase 语义抽查：SMOOTH 0.25→0.15625、0.5→0.5、0.75→0.84375；STEP u<1→0、u=1→1；LINEAR/未知 ease 原样；越界/NaN 夹取",
                BoneTrack.applyEase(AnimTrack.EASE_SMOOTH, 0.25f) == 0.15625f
                        && BoneTrack.applyEase(AnimTrack.EASE_SMOOTH, 0.5f) == 0.5f
                        && BoneTrack.applyEase(AnimTrack.EASE_SMOOTH, 0.75f) == 0.84375f
                        && BoneTrack.applyEase(AnimTrack.EASE_STEP, 0.999f) == 0f
                        && BoneTrack.applyEase(AnimTrack.EASE_STEP, 1f) == 1f
                        && BoneTrack.applyEase(AnimTrack.EASE_LINEAR, 0.3f) == 0.3f
                        && BoneTrack.applyEase(7, 0.3f) == 0.3f
                        && BoneTrack.applyEase(AnimTrack.EASE_LINEAR, Float.NaN) == 0f
                        && BoneTrack.applyEase(AnimTrack.EASE_LINEAR, -1f) == 0f
                        && BoneTrack.applyEase(AnimTrack.EASE_LINEAR, 2f) == 1f);
    }

    /* ------------------------------------------------------------ 第 5 组 */

    private static void testNearest() {
        BoneTrack tr = new BoneTrack();
        tr.putKey(0f, v(0f, 0f, 0f), AnimTrack.EASE_LINEAR);
        tr.putKey(1f, v(1f, 0f, 0f), AnimTrack.EASE_LINEAR);
        tr.putKey(2f, v(2f, 0f, 0f), AnimTrack.EASE_LINEAR);
        check("5 nearest：0.4→0、0.6→1、恰在 1.0→1、1.2→1、1.6→2、100→2、-3→0",
                tr.nearestKeyTime(0.4f) == 0f && tr.nearestKeyTime(0.6f) == 1f
                        && tr.nearestKeyTime(1f) == 1f && tr.nearestKeyTime(1.2f) == 1f
                        && tr.nearestKeyTime(1.6f) == 2f && tr.nearestKeyTime(100f) == 2f
                        && tr.nearestKeyTime(-3f) == 0f);

        BoneTrack tie = new BoneTrack();
        tie.putKey(0f, v(0f, 0f, 0f), AnimTrack.EASE_LINEAR);
        tie.putKey(1f, v(1f, 0f, 0f), AnimTrack.EASE_LINEAR);
        check("5 等距 0.5 取靠前的键 0（与 AnimTrack 一致）；空轨道 NaN；NaN / ±Inf 返回 NaN",
                tie.nearestKeyTime(0.5f) == 0f
                        && Float.isNaN(new BoneTrack().nearestKeyTime(0f))
                        && Float.isNaN(tr.nearestKeyTime(Float.NaN))
                        && Float.isNaN(tr.nearestKeyTime(Float.POSITIVE_INFINITY))
                        && Float.isNaN(tr.nearestKeyTime(Float.NEGATIVE_INFINITY)));
    }

    /* ------------------------------------------------------------ 第 6 组 */

    private static void testRemoveAndReuse() {
        BoneTrack tr = new BoneTrack();
        for (int i = 0; i < 4; i++) tr.putKey(i, v(i, 0f, 0f), AnimTrack.EASE_LINEAR);
        check("6 removeKeyAt(1.0004) 命中容差 true，剩 0,2,3；再删 1.0 / NaN / +Inf 都 false，size 仍 3",
                tr.removeKeyAt(1.0004f) && tr.size() == 3 && times(tr, new float[] {0f, 2f, 3f})
                        && !tr.removeKeyAt(1f) && !tr.removeKeyAt(Float.NaN)
                        && !tr.removeKeyAt(Float.POSITIVE_INFINITY) && tr.size() == 3);
        check("6 删末键 3 与首键 0 后只剩 2；再删 2 后 isEmpty；空轨道再删返回 false",
                tr.removeKeyAt(3f) && tr.removeKeyAt(0f) && times(tr, new float[] {2f})
                        && tr.removeKeyAt(2f) && tr.isEmpty() && !tr.removeKeyAt(2f));

        BoneTrack edge = new BoneTrack();
        edge.putKey(2f, v(1f, 1f, 1f), AnimTrack.EASE_LINEAR);
        boolean hit = edge.removeKeyAt(2.0005f);
        boolean addedAgain = !edge.putKey(2f, v(1f, 1f, 1f), AnimTrack.EASE_LINEAR);
        boolean miss = !edge.removeKeyAt(2.002f);
        check("6 容差边界：2.0005（Δ=0.0005）命中；2.002（Δ=0.002）不命中（删后重放仍剩 1 键）",
                hit && addedAgain && miss && edge.size() == 1);

        BoneTrack re = new BoneTrack();
        re.putKey(0f, v(1f, 0f, 0f), AnimTrack.EASE_LINEAR);
        re.putKey(1f, v(2f, 0f, 0f), AnimTrack.EASE_LINEAR);
        re.clear();
        boolean reuse = re.isEmpty() && re.size() == 0 && re.sample(0.5f) == null
                && Float.isNaN(re.nearestKeyTime(0f)) && !re.putKey(1f, v(5f, 5f, 5f), AnimTrack.EASE_LINEAR)
                && re.size() == 1 && nearV(re.sample(1f), 5f, 5f, 5f, 0f);
        check("6 clear 后：isEmpty、size=0、sample=null、nearest=NaN；可重新 putKey 复用", reuse);
    }

    /* ------------------------------------------------------------ 第 7 组 */

    private static void testBoneTrackCopy() {
        BoneTrack tr = new BoneTrack();
        tr.putKey(0f, v(0.5f, 0.25f, -1f), AnimTrack.EASE_SMOOTH);
        tr.putKey(2f, v(1.5f, 0.75f, -2f), AnimTrack.EASE_STEP);
        BoneTrack cp = tr.copy();
        check("7 copy：size 相同；Key 是新对象、rot 是新 Vec3；t/rot/ease 值一致",
                cp != tr && cp.size() == 2 && cp.keys.get(0) != tr.keys.get(0) && cp.keys.get(1) != tr.keys.get(1)
                        && cp.keys.get(0).rot != tr.keys.get(0).rot && cp.keys.get(1).rot != tr.keys.get(1).rot
                        && cp.keys.get(0).t == 0f && cp.keys.get(1).t == 2f
                        && nearV(cp.keys.get(0).rot, 0.5f, 0.25f, -1f, 0f)
                        && nearV(cp.keys.get(1).rot, 1.5f, 0.75f, -2f, 0f)
                        && cp.keys.get(0).ease == AnimTrack.EASE_SMOOTH && cp.keys.get(1).ease == AnimTrack.EASE_STEP);

        cp.keys.get(0).rot = v(9f, 9f, 9f);
        cp.keys.get(0).ease = AnimTrack.EASE_STEP;
        cp.keys.get(0).t = 0.5f;
        check("7 改副本的键字段（rot/ease/t）不影响原轨道",
                nearV(tr.keys.get(0).rot, 0.5f, 0.25f, -1f, 0f)
                        && tr.keys.get(0).ease == AnimTrack.EASE_SMOOTH && tr.keys.get(0).t == 0f);

        cp.putKey(3f, v(7f, 7f, 7f), AnimTrack.EASE_LINEAR);
        cp.removeKeyAt(2f);
        check("7 副本增删键不影响原轨道：副本 0,3；原轨道仍 0,2",
                cp.size() == 2 && tr.size() == 2
                        && times(cp, new float[] {0.5f, 3f}) && times(tr, new float[] {0f, 2f}));

        BoneTrack cp2 = tr.copy();
        tr.clear();
        check("7 原轨道 clear 后副本仍在且采样正常（t=1：键0 SMOOTH u=0.5→(1.0,0.5,-1.5)）；空轨道 copy 为空",
                tr.isEmpty() && cp2.size() == 2
                        && nearV(cp2.sample(1f), 1f, 0.5f, -1.5f, 0f)
                        && nearV(cp2.keys.get(0).rot, 0.5f, 0.25f, -1f, 0f)
                        && new BoneTrack().copy().isEmpty());
        BoneTrack fresh = new BoneTrack();
        fresh.putKey(0f, v(0.5f, 0.25f, -1f), AnimTrack.EASE_SMOOTH);
        fresh.putKey(2f, v(1.5f, 0.75f, -2f), AnimTrack.EASE_STEP);
        check("7 副本采样与原键集重新搭建的轨道逐位一致（全部探测点）",
                sameSamples(cp2, fresh, PROBES));
    }

    /* ------------------------------------------------------------ 第 8 组 */

    private static void testRigAnimBasics() {
        RigAnim rig = new RigAnim();
        check("8 新 RigAnim：tracks 为空、isEmpty=true、get(0)/get(-1)=null、sample(0,0)=null、removeKey(0,0)=false",
                rig.tracks.isEmpty() && rig.isEmpty() && rig.get(0) == null && rig.get(-1) == null
                        && rig.sample(0, 0f) == null && !rig.removeKey(0, 0f));

        BoneTrack tr2 = rig.ensure(2);
        check("8 ensure(2)：tracks 扩到 3（0/1 为 null、2 为新空轨道）；重复 ensure(2) 返回同一对象；get(2) 同对象",
                rig.tracks.size() == 3 && rig.tracks.get(0) == null && rig.tracks.get(1) == null
                        && rig.tracks.get(2) == tr2 && tr2 != null && tr2.isEmpty()
                        && rig.ensure(2) == tr2 && rig.get(2) == tr2);

        BoneTrack tr0 = rig.ensure(0);
        check("8 ensure 只扩不缩：ensure(0) 返回新 track0、size 仍 3、track2 仍是原对象；get(1)=null、get(3)=null",
                tr0 != null && tr0 != tr2 && rig.tracks.get(0) == tr0 && rig.tracks.size() == 3
                        && rig.get(2) == tr2 && rig.get(1) == null && rig.get(3) == null);

        boolean iae = false;
        try {
            rig.ensure(-1);
        } catch (IllegalArgumentException e) {
            iae = true;
        } catch (Throwable t) {
            iae = false;
        }
        check("8 ensure(-1) 抛 IllegalArgumentException（骨骼下标非法，不静默改绑到 0），tracks 不被改动",
                iae && rig.tracks.size() == 3);

        check("8 仅 ensure / 空轨道时 isEmpty 仍为 true（没有任何关键帧）",
                rig.isEmpty() && rig.get(0).isEmpty() && rig.get(2).isEmpty());

        boolean first2 = rig.putKey(2, 0f, v(0f, 0f, 0f), AnimTrack.EASE_LINEAR);       // false 新增
        boolean second2 = rig.putKey(2, 0f, v(10f, 0f, 0f), AnimTrack.EASE_LINEAR);     // true 覆盖
        boolean first0 = rig.putKey(0, 1f, v(0f, 90f, 0f), AnimTrack.EASE_SMOOTH);      // false 新增
        check("8 putKey(boneIndex,...)：自动 ensure、返回覆盖标志（false 新增 / true 覆盖）；isEmpty=false；tracks.size 仍 3",
                !first2 && second2 && !first0 && !rig.isEmpty() && rig.tracks.size() == 3
                        && rig.get(2).size() == 1 && nearV(rig.get(2).keys.get(0).rot, 10f, 0f, 0f, 0f)
                        && rig.get(0).size() == 1 && nearV(rig.get(0).keys.get(0).rot, 0f, 90f, 0f, 0f));

        rig.putKey(2, 2f, v(20f, 0f, 0f), AnimTrack.EASE_LINEAR);
        Vec3 s21 = rig.sample(2, 1f);
        check("8 get/sample 便利：get(1)=null、sample(1,0.5)=null；sample(2,1)=(15,0,0)、sample(2,3)=(20,0,0)、sample(2,-1)=(10,0,0)；每次返回新 Vec3",
                rig.get(1) == null && rig.sample(1, 0.5f) == null
                        && nearV(s21, 15f, 0f, 0f, 0f) && s21 != rig.get(2).keys.get(0).rot
                        && nearV(rig.sample(2, 3f), 20f, 0f, 0f, 0f)
                        && nearV(rig.sample(2, -1f), 10f, 0f, 0f, 0f)
                        && rig.sample(2, 1f) != s21);

        boolean rm0 = rig.removeKey(0, 1f);
        check("8 removeKey(骨0, 1)：删掉唯一键后该下标置 null、tracks.size 仍 3、骨2 不受影响；再删返回 false",
                rm0 && rig.tracks.size() == 3 && rig.tracks.get(0) == null && rig.get(0) == null
                        && rig.sample(0, 1f) == null && !rig.removeKey(0, 1f)
                        && rig.get(2) != null && rig.get(2).size() == 2);

        boolean rm20 = rig.removeKey(2, 0f);
        boolean rm22 = rig.removeKey(2, 2f);
        check("8 removeKey 依次删掉骨2 两个键：删空后置 null、isEmpty=true、tracks.size 仍 3；空位/越界/负下标返回 false",
                rm20 && rm22 && rig.tracks.size() == 3 && rig.tracks.get(2) == null && rig.isEmpty()
                        && !rig.removeKey(1, 0f) && !rig.removeKey(99, 0f) && !rig.removeKey(-1, 0f));

        // 直接操作 tracks 列表也工作
        RigAnim direct = new RigAnim();
        direct.tracks.add(null);
        direct.tracks.add(new BoneTrack());
        BoneTrack manual = direct.tracks.get(1);
        manual.putKey(0f, v(1f, 2f, 3f), AnimTrack.EASE_LINEAR);
        check("8 直接操作 tracks 列表：get(0)=null、get(1)=手动轨道、sample(1,0)=(1,2,3)、removeKey(1,0) 置 null 后 isEmpty=true",
                direct.get(0) == null && direct.get(1) == manual && !direct.isEmpty()
                        && nearV(direct.sample(1, 0f), 1f, 2f, 3f, 0f)
                        && direct.removeKey(1, 0f) && direct.tracks.size() == 2
                        && direct.tracks.get(1) == null && direct.isEmpty());

        boolean ext = !rig.putKey(4, 0f, v(4f, 4f, 4f), AnimTrack.EASE_LINEAR);
        check("8 putKey(4) 从现有 size=3 扩展到 5：0..3 为 null、4 为新轨道并可用",
                ext && rig.tracks.size() == 5 && rig.get(0) == null && rig.get(3) == null
                        && rig.get(4) != null && nearV(rig.sample(4, 0f), 4f, 4f, 4f, 0f));

        rig.clear();
        boolean cleared = rig.tracks.isEmpty() && rig.isEmpty() && rig.get(4) == null && rig.sample(4, 0f) == null;
        boolean reuse = !rig.putKey(1, 0f, v(7f, 7f, 7f), AnimTrack.EASE_LINEAR);
        check("8 clear：tracks 清空、isEmpty=true、get/sample 为 null；可重新 putKey 复用（putKey(1) 长到 size=2、0 为 null）",
                cleared && reuse && rig.tracks.size() == 2 && rig.tracks.get(0) == null
                        && nearV(rig.sample(1, 0f), 7f, 7f, 7f, 0f));
    }

    /* ------------------------------------------------------------ 第 9 组 */

    private static void testRigAnimCopy() {
        RigAnim rig = new RigAnim();
        rig.tracks.add(null);
        BoneTrack b1 = new BoneTrack();
        b1.putKey(0f, v(1f, 0f, 0f), AnimTrack.EASE_LINEAR);
        b1.putKey(2f, v(3f, 0f, 0f), AnimTrack.EASE_STEP);
        rig.tracks.add(b1);
        rig.tracks.add(null);
        rig.tracks.add(new BoneTrack()); // 非 null 空轨道
        BoneTrack b4 = new BoneTrack();
        b4.putKey(1f, v(0f, 90f, 0f), AnimTrack.EASE_SMOOTH);
        rig.tracks.add(b4);

        RigAnim cp = rig.copy();
        check("9 copy 深拷贝：tracks 新列表、长度与 null 布局一致（0/2 null、3 独立空轨道、1/4 独立 BoneTrack）",
                cp != rig && cp.tracks != rig.tracks && cp.tracks.size() == 5
                        && cp.tracks.get(0) == null && cp.tracks.get(2) == null
                        && cp.tracks.get(1) != null && cp.tracks.get(1) != b1
                        && cp.tracks.get(3) != null && cp.tracks.get(3) != rig.tracks.get(3) && cp.tracks.get(3).isEmpty()
                        && cp.tracks.get(4) != null && cp.tracks.get(4) != b4);

        check("9 copy 的键与 Vec3 都是新对象、值一致（骨1: 2 键 LINEAR/STEP；骨4: 1 键 SMOOTH）",
                cp.get(1).size() == 2 && cp.get(1).keys.get(0) != b1.keys.get(0) && cp.get(1).keys.get(1) != b1.keys.get(1)
                        && cp.get(1).keys.get(0).rot != b1.keys.get(0).rot
                        && nearV(cp.get(1).keys.get(0).rot, 1f, 0f, 0f, 0f)
                        && nearV(cp.get(1).keys.get(1).rot, 3f, 0f, 0f, 0f)
                        && cp.get(1).keys.get(0).ease == AnimTrack.EASE_LINEAR
                        && cp.get(1).keys.get(1).ease == AnimTrack.EASE_STEP
                        && cp.get(4).size() == 1 && cp.get(4).keys.get(0) != b4.keys.get(0)
                        && nearV(cp.get(4).keys.get(0).rot, 0f, 90f, 0f, 0f)
                        && cp.get(4).keys.get(0).ease == AnimTrack.EASE_SMOOTH);

        // 改副本：覆盖 / 新增 / 改键 rot / 删键 / 填 gap
        cp.putKey(1, 2f, v(99f, 0f, 0f), AnimTrack.EASE_LINEAR);
        cp.get(1).keys.get(0).rot = v(7f, 7f, 7f);
        cp.putKey(4, 1.5f, v(0f, 0f, 45f), AnimTrack.EASE_LINEAR);
        cp.removeKey(4, 1f);
        cp.tracks.set(2, new BoneTrack());
        check("9 改副本（覆盖/改 rot/新增/删键/填 gap）不影响原 RigAnim：原骨1 仍 (1,0,0)@0、(3,0,0)@2；原骨4 仍 (0,90,0)@1；原 gap2 仍 null",
                nearV(rig.get(1).keys.get(0).rot, 1f, 0f, 0f, 0f)
                        && nearV(rig.get(1).keys.get(1).rot, 3f, 0f, 0f, 0f) && rig.get(1).size() == 2
                        && nearV(rig.get(4).keys.get(0).rot, 0f, 90f, 0f, 0f) && rig.get(4).size() == 1
                        && rig.tracks.get(2) == null && rig.tracks.size() == 5);

        // 反向：改原对象不影响副本
        rig.putKey(1, 0f, v(50f, 50f, 50f), AnimTrack.EASE_LINEAR);
        rig.removeKey(4, 1f);
        rig.ensure(5).putKey(0f, v(5f, 5f, 5f), AnimTrack.EASE_LINEAR);
        check("9 改原对象（覆盖骨1@0、删光骨4、ensure(5) 扩展）不影响副本：副本仍长 5、骨1@0=(7,7,7)、骨1@2=(99,0,0)、骨4 仅剩 @1.5=(0,0,45)、gap2 仍非 null",
                rig.tracks.size() == 6 && rig.tracks.get(4) == null
                        && nearV(rig.get(1).keys.get(0).rot, 50f, 50f, 50f, 0f)
                        && cp.tracks.size() == 5 && cp.get(4) != null && cp.get(4).size() == 1
                        && cp.get(4).keys.get(0).t == 1.5f && nearV(cp.get(4).keys.get(0).rot, 0f, 0f, 45f, 0f)
                        && nearV(cp.get(1).keys.get(0).rot, 7f, 7f, 7f, 0f)
                        && nearV(cp.get(1).keys.get(1).rot, 99f, 0f, 0f, 0f)
                        && cp.tracks.get(2) != null);

        RigAnim cp2 = rig.copy();
        rig.clear();
        check("9 原对象 clear 后副本仍完整：副本长 6、骨1 两键@0=(50,50,50)/@2=(3,0,0)、骨5 一键@0=(5,5,5)、骨4=null；采样正常",
                rig.tracks.isEmpty() && rig.isEmpty()
                        && cp2.tracks.size() == 6 && cp2.get(4) == null
                        && cp2.get(1).size() == 2
                        && nearV(cp2.get(1).keys.get(0).rot, 50f, 50f, 50f, 0f)
                        && cp2.get(1).keys.get(1).t == 2f && nearV(cp2.get(1).keys.get(1).rot, 3f, 0f, 0f, 0f)
                        && nearV(cp2.sample(1, 0f), 50f, 50f, 50f, 0f)
                        && cp2.get(5) != null && nearV(cp2.sample(5, 0f), 5f, 5f, 5f, 0f));

        RigAnim empty = new RigAnim();
        RigAnim emptyCp = empty.copy();
        check("9 空 RigAnim copy：tracks 为空、isEmpty=true、列表不共享",
                emptyCp != empty && emptyCp.tracks != empty.tracks && emptyCp.isEmpty());
    }

    /* ------------------------------------------------------------ 第 10 组 */

    private static void testSkeletonIntegration() {
        MeshData mesh = mesh(0, 0, 0, 1, 0, 0, 2, 0, 0, -2, 0, 0,
                0, 3, 0, 1, 3, 0, 0, 6, 0, 1, 6, 0, -2, 6, 0);
        Skeleton sk = Skeleton.chain(mesh, 3);
        check("10 集成准备：9 顶点网格沿 Y 生成 3 根骨链 (0,0,0)(0,3,0)(0,6,0)，自动绑定合法",
                sk.bones.size() == 3 && sk.boundVertexCount == 9 && validBindings(sk));

        RigAnim rootAnim = new RigAnim();
        rootAnim.putKey(0, 0f, v(0f, 0f, 0f), AnimTrack.EASE_LINEAR);
        rootAnim.putKey(0, 2f, v(0f, 90f, 0f), AnimTrack.EASE_LINEAR);
        applyPose(sk, rootAnim, 1f);
        float c = (float) Math.cos(Math.PI / 4.0);
        float s = (float) Math.sin(Math.PI / 4.0);
        float[] sp = sk.skinPositions(mesh);
        check("10 集成：RigAnim 采样写 poseRot → 蒙皮。t=1 根骨 45°：根关节 (0,0,0) 不动；v1(1,0,0)→(cos45,0,-sin45)；其它骨骼无轨道保持 0",
                nearV(sk.bones.get(0).poseRot, 0f, 45f, 0f, 1e-4f)
                        && nearV(sk.bones.get(1).poseRot, 0f, 0f, 0f, 0f)
                        && nearV(sk.bones.get(2).poseRot, 0f, 0f, 0f, 0f)
                        && nearPos(sp, 0, 0f, 0f, 0f, 1e-4f)
                        && nearPos(sp, 1, c, 0f, -s, 1e-4f));

        applyPose(sk, rootAnim, 2f);
        sp = sk.skinPositions(mesh);
        check("10 集成：t=2 根骨 90°：根关节不动；v1(1,0,0)→(0,0,-1)；v7(1,6,0)→(0,6,-1) 与 v8(-2,6,0)→(0,6,2) 继承根旋转",
                nearV(sk.bones.get(0).poseRot, 0f, 90f, 0f, 1e-4f)
                        && nearPos(sp, 0, 0f, 0f, 0f, 1e-4f)
                        && nearPos(sp, 1, 0f, 0f, -1f, 1e-4f)
                        && nearPos(sp, 7, 0f, 6f, -1f, 1e-4f)
                        && nearPos(sp, 8, 0f, 6f, 2f, 1e-4f));

        // 切到只动骨2 的轨道：applyPose 里先 resetPose，旧根骨姿态不残留
        RigAnim tipAnim = new RigAnim();
        tipAnim.putKey(2, 0f, v(0f, 0f, 0f), AnimTrack.EASE_LINEAR);
        tipAnim.putKey(2, 1f, v(0f, 90f, 0f), AnimTrack.EASE_LINEAR);
        applyPose(sk, tipAnim, 1f);
        float[] sp2 = sk.skinPositions(mesh);
        float w = (float) (Math.sqrt(10.0) / (1.0 + Math.sqrt(10.0))); // v7=(1,6,0) 自动绑定：骨2 权重 √10/(1+√10)、骨1 其余
        check("10 集成：切换轨道后 resetPose 清掉旧根骨姿态；仅骨2 转 90°：骨0/骨1 为 0，v1 仍 (1,0,0)，v7 按权重混合 → (1-w,6,-w)",
                nearV(sk.bones.get(0).poseRot, 0f, 0f, 0f, 0f)
                        && nearV(sk.bones.get(1).poseRot, 0f, 0f, 0f, 0f)
                        && nearV(sk.bones.get(2).poseRot, 0f, 90f, 0f, 1e-4f)
                        && nearPos(sp2, 1, 1f, 0f, 0f, 1e-4f)
                        && nearPos(sp2, 7, 1f - w, 6f, -w, 1e-4f)
                        && nearPos(sp2, 0, 0f, 0f, 0f, 1e-4f));

        // 摆好姿态后 copy 独立
        Skeleton cp = sk.copy();
        cp.resetPose();
        float[] cpSp = cp.skinPositions(mesh);
        check("10 摆好姿态后 Skeleton.copy() 独立：副本 resetPose 后蒙皮=原位；原骨架仍保持骨2 90°（v7 仍 (1-w,6,-w)）",
                maxDiff(cpSp, mesh.pos) < 1e-4f
                        && nearPos(sk.skinPositions(mesh), 7, 1f - w, 6f, -w, 1e-4f));
    }

    /* ------------------------------------------------------------ 测试工具 */

    private static Vec3 v(float x, float y, float z) {
        return new Vec3(x, y, z);
    }

    private static MeshData mesh(float... coords) {
        return new MeshData(coords, new short[0]);
    }

    /** 同时维护一对语义应完全相同的轨道：AnimTrack（旋转分量）与 BoneTrack。 */
    private static final class Both {
        final AnimTrack a = new AnimTrack();
        final BoneTrack b = new BoneTrack();
    }

    /** 同参数同时写两条轨道，返回 putKey 返回值是否一致。 */
    private static boolean putBoth(Both both, float t, Vec3 rot, int ease) {
        boolean ra = both.a.putKey(t, Vec3.zero(), rot, Vec3.one(), ease);
        boolean rb = both.b.putKey(t, rot, ease);
        return ra == rb;
    }

    private static boolean removeBoth(Both both, float t) {
        boolean ra = both.a.removeKeyAt(t);
        boolean rb = both.b.removeKeyAt(t);
        return ra == rb;
    }

    private static boolean put(BoneTrack tr, float t, float rx, float ry, float rz, int ease) {
        return tr.putKey(t, v(rx, ry, rz), ease);
    }

    private static boolean times(BoneTrack tr, float[] expected) {
        if (tr.size() != expected.length) return false;
        for (int i = 0; i < expected.length; i++) {
            if (tr.keys.get(i).t != expected[i]) return false;
        }
        return true;
    }

    private static boolean near(float a, float b, float eps) {
        return Math.abs(a - b) <= eps;
    }

    private static boolean nearV(Vec3 v, float x, float y, float z, float eps) {
        return v != null && near(v.x, x, eps) && near(v.y, y, eps) && near(v.z, z, eps);
    }

    private static boolean nearPos(float[] pos, int i, float x, float y, float z, float eps) {
        int o = i * 3;
        return pos != null && o + 2 < pos.length
                && near(pos[o], x, eps) && near(pos[o + 1], y, eps) && near(pos[o + 2], z, eps);
    }

    private static float maxDiff(float[] a, float[] b) {
        if (a == null || b == null || a.length != b.length) return Float.POSITIVE_INFINITY;
        float m = 0f;
        for (int i = 0; i < a.length; i++) {
            float d = Math.abs(a[i] - b[i]);
            if (Float.isNaN(d)) return Float.POSITIVE_INFINITY;
            if (d > m) m = d;
        }
        return m;
    }

    /** 两个 Vec3 逐位相同（null 视为相同；NaN 位模式也严格比较）。 */
    private static boolean vecBitsEqual(Vec3 a, Vec3 b) {
        if (a == null || b == null) return a == b;
        return Float.floatToIntBits(a.x) == Float.floatToIntBits(b.x)
                && Float.floatToIntBits(a.y) == Float.floatToIntBits(b.y)
                && Float.floatToIntBits(a.z) == Float.floatToIntBits(b.z);
    }

    private static boolean keysParity(AnimTrack a, BoneTrack b) {
        if (a.keys.size() != b.keys.size()) return false;
        for (int i = 0; i < a.keys.size(); i++) {
            AnimTrack.Key ka = a.keys.get(i);
            BoneTrack.Key kb = b.keys.get(i);
            if (Float.floatToIntBits(ka.t) != Float.floatToIntBits(kb.t)) return false;
            if (ka.ease != kb.ease) return false;
            if (!vecBitsEqual(ka.rot, kb.rot)) return false;
        }
        return true;
    }

    /** AnimTrack.sample 的旋转分量 vs BoneTrack.sample：逐位比较（含 null 语义）。 */
    private static boolean sampleParity(AnimTrack a, BoneTrack b, float t) {
        Vec3[] sa = a.sample(t);
        Vec3 sb = b.sample(t);
        if (sa == null || sb == null) return sa == null && sb == null;
        return vecBitsEqual(sa[1], sb);
    }

    private static boolean nearestParity(AnimTrack a, BoneTrack b, float t) {
        float na = a.nearestKeyTime(t);
        float nb = b.nearestKeyTime(t);
        return Float.floatToIntBits(na) == Float.floatToIntBits(nb);
    }

    /** 键集 + nearest + 全部探测点（含 ±0.37 扰动）的完整对拍。 */
    private static boolean parity(AnimTrack a, BoneTrack b, float[] probes) {
        if (!keysParity(a, b)) return false;
        for (int i = 0; i < probes.length; i++) {
            float t = probes[i];
            if (!sampleParity(a, b, t)) return false;
            if (!nearestParity(a, b, t)) return false;
            if (!sampleParity(a, b, t + 0.37f)) return false;
            if (!sampleParity(a, b, t - 0.37f)) return false;
        }
        return true;
    }

    private static boolean sameSamples(BoneTrack a, BoneTrack b, float[] probes) {
        for (int i = 0; i < probes.length; i++) {
            if (!vecBitsEqual(a.sample(probes[i]), b.sample(probes[i]))) return false;
        }
        return true;
    }

    /** 确定性 LCG（不依赖 java.util.Random 实现细节）。 */
    private static long mix(long s) {
        return s * 6364136223846793005L + 1442695040888963407L;
    }

    private static float unit(long s) {
        return ((s >>> 40) & 0xFFFFFFL) / 16777216f;
    }

    /** 模拟 v0.14 每帧流程：resetPose → 逐骨骼采样写 poseRot（无轨道保持 0）。 */
    private static void applyPose(Skeleton sk, RigAnim anim, float t) {
        sk.resetPose();
        for (int i = 0; i < sk.bones.size(); i++) {
            Vec3 r = anim.sample(i, t);
            if (r != null) sk.bones.get(i).poseRot = r;
        }
    }

    private static boolean validBindings(Skeleton sk) {
        int n = Math.min(sk.boundVertexCount, Math.min(sk.boneA.length, Math.min(sk.boneB.length, sk.weightA.length)));
        int bn = sk.bones.size();
        if (n != sk.boundVertexCount) return false;
        for (int i = 0; i < n; i++) {
            int a = sk.boneA[i], b = sk.boneB[i];
            float w = sk.weightA[i];
            if (a < 0 || a >= bn) return false;
            if (Float.isNaN(w) || Float.isInfinite(w) || w <= 0f || w > 1f) return false;
            if (b == -1) {
                if (w != 1f) return false;
            } else {
                if (b < 0 || b >= bn || b == a) return false;
                if (Math.abs(w + (1f - w) - 1f) > 1e-6f) return false;
            }
        }
        return true;
    }

    private static void check(String what, boolean ok) {
        if (ok) {
            passed++;
            System.out.println("PASS  " + what);
        } else {
            failed++;
            System.out.println("FAIL  " + what);
        }
    }

    private static void failGroup(String group, Throwable t) {
        failed++;
        System.out.println("FAIL  " + group + " 抛异常: " + t);
        t.printStackTrace(System.out);
    }
}
