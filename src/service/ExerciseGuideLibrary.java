package service;

import model.Exercise;
import util.LanguageManager;

import java.util.LinkedHashMap;
import java.util.Map;

/**
 * 动作教学库（纯文字要领 + 肌群提示）。
 *
 * <p>按动作名称（默认动作使用中文名存储）内置核心动作的要领：
 * 目标肌群来自 {@link Exercise#getMuscleGroup()}，协同肌群与要领为文本数据。
 * 未收录的动作（例如用户自定义动作）返回基于目标肌群的通用建议。
 */
public final class ExerciseGuideLibrary {

    private record Guide(String synergyZh, String synergyEn, String[] cuesZh, String[] cuesEn) {
    }

    private static final Map<String, Guide> GUIDES = new LinkedHashMap<>();

    private ExerciseGuideLibrary() {
    }

    private static void add(String name, String synergyZh, String synergyEn,
                            String[] cuesZh, String[] cuesEn) {
        GUIDES.put(name, new Guide(synergyZh, synergyEn, cuesZh, cuesEn));
    }

    static {
        add("深蹲", "臀部、核心", "glutes, core",
                new String[]{"双脚与肩同宽、脚尖略外展，杠铃放在上背稳定位置",
                        "屈髋屈膝下蹲至大腿接近平行，膝盖方向与脚尖一致",
                        "下蹲吸气、站起呼气，全程收紧核心、保持背部中立",
                        "避免膝盖内扣、弓腰或脚跟离地"},
                new String[]{"Feet shoulder-width apart, toes slightly out; bar on the upper back",
                        "Hinge hips and knees down until thighs are near parallel; knees track over toes",
                        "Inhale on the way down, exhale on the way up; brace the core and keep a neutral back",
                        "Avoid knee valgus, rounding the back, or heels lifting"});
        add("卧推", "肱三头肌、肩部", "triceps, shoulders",
                new String[]{"肩胛骨后收下沉，双脚踩实地面，握距略宽于肩",
                        "控制杠铃下放至胸部中下段，再沿略斜的轨迹推起",
                        "下放吸气、推起呼气，保持手腕中立",
                        "避免肩部前移、肘部完全外展或臀部离凳"},
                new String[]{"Retract and depress the shoulder blades, feet planted, grip slightly wider than shoulders",
                        "Lower the bar under control to the mid-lower chest, press back on a slight diagonal",
                        "Inhale on the way down, exhale while pressing; keep wrists neutral",
                        "Avoid shoulders rolling forward, elbows flaring 90°, or hips lifting off the bench"});
        add("硬拉", "臀部、腘绳肌", "glutes, hamstrings",
                new String[]{"杠铃贴近小腿，屈髋屈膝抓杠，背部保持中立",
                        "伸髋伸膝同步发力，杠铃贴腿向上，站直后收臀",
                        "起始前吸气收紧核心，锁定后呼气",
                        "避免弓背、耸肩或杠铃远离身体"},
                new String[]{"Bar close to the shins, hinge and bend knees, keep a neutral spine",
                        "Extend hips and knees together, bar stays close to the legs, finish with glutes squeezed",
                        "Brace and inhale before the pull, exhale after lockout",
                        "Avoid rounding the back, shrugging, or letting the bar drift away"});
        add("推举", "肱三头肌、核心", "triceps, core",
                new String[]{"站姿与肩同宽，杠铃置于锁骨前，核心收紧",
                        "垂直向上推起，杠铃经过面部时头部略后收",
                        "上推呼气、下放吸气，全程控制",
                        "避免塌腰、过度仰头或借助下肢弹动"},
                new String[]{"Stand shoulder-width, bar at the collarbone, core braced",
                        "Press vertically; move the head slightly back as the bar passes the face",
                        "Exhale while pressing, inhale on the way down, stay controlled",
                        "Avoid arching the lower back, over-tilting the head, or leg drive"});
        add("肩推", "肱三头肌、上胸", "triceps, upper chest",
                new String[]{"坐姿或站姿，哑铃/杠铃位于肩部两侧，手肘略前",
                        "向上推至手臂接近伸直，顶端不过度锁死",
                        "上推呼气、下放吸气，保持肩胛稳定",
                        "避免耸肩、腰部反弓或下放过快"},
                new String[]{"Seated or standing, weights at shoulder level with elbows slightly forward",
                        "Press up until arms are nearly straight; do not fully lock out",
                        "Exhale while pressing, inhale on the way down, keep shoulder blades stable",
                        "Avoid shrugging, over-arching the lower back, or dropping too fast"});
        add("划船", "肱二头肌、后束", "biceps, rear delts",
                new String[]{"俯身或坐姿，背部平直，核心收紧",
                        "肘部贴近身体向后拉，肩胛骨向后下方收紧",
                        "拉时呼气、还原吸气，控制离心",
                        "避免含胸驼背、耸肩或借助身体惯性"},
                new String[]{"Hinge or seated position, flat back and braced core",
                        "Pull elbows back close to the body and squeeze the shoulder blades down and back",
                        "Exhale while pulling, inhale on the return, control the eccentric",
                        "Avoid rounding the back, shrugging, or using momentum"});
        add("杠铃划船", "肱二头肌、下背", "biceps, lower back",
                new String[]{"屈髋俯身约 45°，背部中立，杠铃自然下垂",
                        "向腹部方向拉起杠铃，顶端肩胛收紧",
                        "拉起呼气、下放吸气，全程核心稳定",
                        "避免弓背、猛甩或用腰部借力"},
                new String[]{"Hinge to about 45°, neutral back, bar hanging naturally",
                        "Row the bar toward the abdomen and squeeze the shoulder blades at the top",
                        "Exhale while rowing, inhale on the way down, keep the core stable",
                        "Avoid rounding the back, jerking, or using the lower back to swing"});
        add("弯举", "前臂", "forearms",
                new String[]{"站姿，手臂自然下垂握杠，手肘固定在体侧",
                        "屈肘将重量举至前臂接近垂直，再控制下放",
                        "上举呼气、下放吸气，离心阶段放慢",
                        "避免身体摆动、手肘前移或借力甩起"},
                new String[]{"Standing with arms hanging, elbows pinned to the sides",
                        "Curl until the forearms are near vertical, then lower under control",
                        "Exhale while curling, inhale on the way down, slow the eccentric",
                        "Avoid swinging the body, drifting elbows forward, or using momentum"});
        add("腿举", "臀部、腘绳肌", "glutes, hamstrings",
                new String[]{"背部和臀部贴紧靠垫，双脚与肩同宽踩在踏板上",
                        "屈膝下放至大腿接近胸部，再蹬起但不锁死膝盖",
                        "下放吸气、蹬起呼气，膝盖方向对准脚尖",
                        "避免膝盖内扣、腰部离开靠垫或膝盖完全锁死"},
                new String[]{"Back and hips against the pad, feet shoulder-width on the platform",
                        "Lower until thighs approach the chest, then press without locking the knees",
                        "Inhale on the way down, exhale while pressing, knees track over toes",
                        "Avoid knee valgus, hips lifting off the pad, or locking the knees"});
        add("腿弯举", "小腿", "calves",
                new String[]{"俯卧或坐姿固定大腿，滚垫位于脚踝上方",
                        "屈膝将滚垫拉向臀部，再控制下放",
                        "屈膝呼气、还原吸气，动作缓慢",
                        "避免借力猛拉、骨盆抬起或下放过快"},
                new String[]{"Lie or sit with thighs fixed, pad just above the ankles",
                        "Curl the pad toward the glutes, then lower under control",
                        "Exhale while curling, inhale on the return, move slowly",
                        "Avoid jerking, lifting the hips, or dropping too fast"});
        add("提踵", "小腿深层", "deep calves",
                new String[]{"前脚掌踩在踏板边缘，脚跟悬空，膝盖微屈",
                        "踮起脚尖到最高点停顿，再缓慢下放",
                        "踮起呼气、下放吸气，保持平衡",
                        "避免借助弹动、膝盖超伸或幅度过小"},
                new String[]{"Ball of the foot on the platform edge, heel hanging, knees slightly bent",
                        "Rise to the top and pause, then lower slowly",
                        "Exhale while rising, inhale on the way down, keep balance",
                        "Avoid bouncing, locking the knees, or using a tiny range"});
        add("卷腹", "腹部深层", "deep abs",
                new String[]{"仰卧屈膝，双脚踩地，双手置于耳侧或胸前",
                        "用腹部发力抬起肩胛骨，下背贴地，再缓慢还原",
                        "抬起呼气、还原吸气，颈部放松",
                        "避免用手拉扯头部、用惯性甩起或下背离地"},
                new String[]{"Lie on your back, knees bent, feet planted, hands at the ears or chest",
                        "Curl the shoulder blades up with the abs, keep the lower back down, then lower slowly",
                        "Exhale while curling up, inhale on the way down, keep the neck relaxed",
                        "Avoid pulling the head with your hands, using momentum, or lifting the lower back"});
        add("平板支撑", "肩部、臀部", "shoulders, glutes",
                new String[]{"肘部在肩下方支撑，身体从头到脚跟成一条直线",
                        "收紧核心与臀部，保持稳定呼吸，不塌腰不撅臀",
                        "保持均匀呼吸，时间到了再放下",
                        "避免塌腰、耸肩或憋气"},
                new String[]{"Elbows under shoulders, body in a straight line from head to heels",
                        "Brace the core and glutes, breathe steadily, no sagging or piking",
                        "Keep breathing evenly and hold for the planned time",
                        "Avoid sagging hips, shrugging, or holding your breath"});
        add("引体向上", "肱二头肌、核心", "biceps, core",
                new String[]{"正握单杠，握距略宽于肩，身体自然悬垂",
                        "肩胛下沉后收紧背部，将身体拉起至下巴过杠",
                        "向上拉起呼气、下放吸气，控制离心",
                        "避免摆动借力、耸肩或下放不到位"},
                new String[]{"Overhand grip slightly wider than shoulders, hang with control",
                        "Depress the shoulder blades and pull until the chin clears the bar",
                        "Exhale while pulling up, inhale on the way down, control the eccentric",
                        "Avoid swinging, shrugging, or a partial range"});
        add("俯卧撑", "肱三头肌、肩部", "triceps, shoulders",
                new String[]{"双手略宽于肩撑地，身体从头到脚跟成一条直线",
                        "屈肘下放至胸部接近地面，再推起还原",
                        "下放吸气、推起呼气，核心收紧",
                        "避免塌腰、撅臀或肘部完全外展"},
                new String[]{"Hands slightly wider than shoulders, body in a straight line",
                        "Lower until the chest is near the floor, then press back up",
                        "Inhale on the way down, exhale while pressing, core braced",
                        "Avoid sagging hips, piking, or elbows flaring fully outward"});
        add("自重深蹲", "臀部、核心", "glutes, core",
                new String[]{"双脚与肩同宽，脚尖略外展，手臂前平举保持平衡",
                        "屈髋屈膝下蹲至大腿平行，再站起",
                        "下蹲吸气、站起呼气，膝盖对准脚尖",
                        "避免膝盖内扣、脚跟离地或弓腰"},
                new String[]{"Feet shoulder-width, toes slightly out, arms forward for balance",
                        "Squat down until thighs are parallel, then stand up",
                        "Inhale going down, exhale standing up; knees track over toes",
                        "Avoid knee valgus, heels lifting, or rounding the back"});
        add("双杠臂屈伸", "肱三头肌、肩部", "triceps, shoulders",
                new String[]{"双手撑住双杠，身体略前倾，肩部下沉",
                        "屈肘下放至肩部略低于肘部，再撑起",
                        "下放吸气、撑起呼气，控制节奏",
                        "避免耸肩、下放过深或借助摆动"},
                new String[]{"Support on the bars with a slight forward lean and shoulders down",
                        "Lower until the shoulders are slightly below the elbows, then press up",
                        "Inhale on the way down, exhale while pressing, control the tempo",
                        "Avoid shrugging, going excessively deep, or swinging"});
        add("臂屈伸", "前臂", "forearms",
                new String[]{"固定上臂，只有前臂移动，肘部指向稳定",
                        "屈肘将重量下放至脑后或体侧，再伸肘还原",
                        "伸肘呼气、下放吸气，动作匀速",
                        "避免上臂晃动、借力或下放过快"},
                new String[]{"Keep the upper arm fixed, only the forearm moves, elbow stable",
                        "Bend the elbow to lower the weight, then extend back to the start",
                        "Exhale while extending, inhale on the way down, move evenly",
                        "Avoid upper arm swinging, momentum, or dropping too fast"});
        add("侧平举", "斜方肌", "traps",
                new String[]{"站姿，哑铃位于体侧，手肘微屈",
                        "向两侧抬起至与肩同高，再缓慢下放",
                        "抬起呼气、下放吸气，肩膀下沉",
                        "避免耸肩、借力甩起或抬得过高"},
                new String[]{"Standing, dumbbells at the sides, elbows slightly bent",
                        "Raise out to the sides to shoulder height, then lower slowly",
                        "Exhale while raising, inhale on the way down, keep shoulders down",
                        "Avoid shrugging, swinging, or lifting above shoulder height"});
        add("弓箭步", "臀部、核心", "glutes, core",
                new String[]{"站姿，向前跨出一步，前脚掌踩实",
                        "下蹲至前腿大腿平行、后膝接近地面，再蹬起换边",
                        "下蹲吸气、蹬起呼气，躯干保持直立",
                        "避免前膝内扣、后膝撞地或身体前倾"},
                new String[]{"Stand tall, step forward and plant the front foot",
                        "Lower until the front thigh is parallel and the back knee nears the floor, then drive up",
                        "Inhale going down, exhale driving up, keep the torso upright",
                        "Avoid front knee valgus, slamming the back knee, or leaning forward"});
        add("波比跳", "腿部、核心、胸部", "legs, core, chest",
                new String[]{"站姿开始，下蹲双手撑地，双脚向后跳成俯卧撑姿势",
                        "完成一次俯卧撑后收回双腿，向上跳起并击掌",
                        "下蹲吸气、起跳呼气，保持节奏",
                        "避免塌腰、落地膝盖内扣或动作变形"},
                new String[]{"From standing, squat and place hands down, jump feet back to a plank",
                        "Do a push-up, jump the feet back in, then jump up with a clap",
                        "Inhale on the way down, exhale on the jump, keep a steady rhythm",
                        "Avoid sagging hips, knee valgus on landing, or sloppy form"});
        add("登山者", "腿部、肩部", "legs, shoulders",
                new String[]{"从俯卧撑姿势开始，核心收紧，身体成直线",
                        "交替将膝盖快速收向胸部，保持髋部稳定",
                        "保持均匀呼吸，不要憋气",
                        "避免髋部上下晃动、塌腰或脚掌重砸"},
                new String[]{"Start in a plank, core braced and body straight",
                        "Drive knees toward the chest alternately while keeping hips stable",
                        "Breathe evenly; do not hold your breath",
                        "Avoid hips bouncing, sagging, or slamming the feet"});
        add("高抬腿", "腿部、核心", "legs, core",
                new String[]{"站姿，核心收紧，身体略微前倾",
                        "交替将膝盖抬高至髋部附近，手臂自然摆动",
                        "保持快速而均匀的呼吸",
                        "避免弯腰驼背、落地过重或膝盖内扣"},
                new String[]{"Stand tall, core braced, slight forward lean",
                        "Drive knees up toward hip height alternately, arms swing naturally",
                        "Keep a fast, even breathing rhythm",
                        "Avoid rounding the back, heavy landings, or knee valgus"});
        add("开合跳", "腿部、肩部", "legs, shoulders",
                new String[]{"站姿并腿，手臂自然下垂",
                        "跳起时双脚分开、双手举过头顶，再跳回并腿",
                        "起跳呼气、落地吸气，保持弹性落地",
                        "避免膝盖内扣、落地僵硬或幅度过大失控"},
                new String[]{"Stand with feet together and arms down",
                        "Jump the feet apart while raising arms overhead, then jump back",
                        "Exhale on the jump out, inhale on landing, land softly",
                        "Avoid knee valgus, stiff landings, or losing control"});

        add("上斜卧推", "三角肌前束、肱三头肌", "front delts, triceps",
                new String[]{"调整凳面 30–45°，肩胛骨后收下沉，双脚踩实", "杠铃下放至锁骨下方，沿略斜轨迹推起",
                        "下放吸气、推起呼气，手腕保持中立", "避免拱腰过大、肘部过度外展"},
                new String[]{"Set the bench to 30–45°, retract the shoulder blades, feet planted",
                        "Lower the bar to just below the collarbone and press on a slight diagonal",
                        "Inhale on the way down, exhale while pressing, keep wrists neutral",
                        "Avoid excessive arching or flaring the elbows"});
        add("哑铃卧推", "胸大肌、肱三头肌", "chest, triceps",
                new String[]{"哑铃位于胸部两侧，肩胛骨后收，双脚踩实", "向上推至手臂接近伸直，顶端不锁死",
                        "下放吸气、推起呼气，控制哑铃轨迹", "避免哑铃在顶端相撞或下放过深"},
                new String[]{"Dumbbells at chest level, shoulder blades retracted, feet planted",
                        "Press until arms are almost straight; do not lock out hard",
                        "Inhale down, exhale up, control the dumbbell path",
                        "Avoid clanging dumbbells at the top or lowering too deep"});
        add("坐姿划船", "背阔肌、斜方肌中部", "lats, mid traps",
                new String[]{"坐姿挺胸，把手拉向腹部，肩胛骨先收后拉", "肘部贴近身体，拉至腹部后停顿 1 秒",
                        "后拉呼气、还原吸气，控制离心", "避免含胸、耸肩或靠腰部借力"},
                new String[]{"Sit tall, pull the handle to the abdomen, retract the shoulder blades first",
                        "Keep elbows close, pause for a second at the abdomen",
                        "Exhale on the pull, inhale on the return, control the eccentric",
                        "Avoid rounding the back, shrugging, or using lower-back momentum"});
        add("高位下拉", "背阔肌、肱二头肌", "lats, biceps",
                new String[]{"握距略宽于肩，挺胸略后仰，肩胛骨下沉", "将横杆拉至锁骨附近，肘部向下向后",
                        "下拉呼气、还原吸气，控制回放", "避免身体大幅后摆或颈后下拉"},
                new String[]{"Grip slightly wider than shoulders, chest up, slight lean, shoulder blades down",
                        "Pull the bar to near the collarbone, elbows down and back",
                        "Exhale on the pull, inhale on the return, control the way up",
                        "Avoid swinging the torso or pulling behind the neck"});
        add("面拉", "三角肌后束、斜方肌中下部", "rear delts, mid-lower traps",
                new String[]{"绳索调至面部高度，双手对握，核心收紧", "将绳索拉向面部，肘部抬起并向两侧打开",
                        "后拉呼气、还原吸气，保持肩胛稳定", "避免耸肩或腰部前顶"},
                new String[]{"Set the cable at face height, neutral grip, core braced",
                        "Pull the rope toward the face, elbows high and out to the sides",
                        "Exhale on the pull, inhale on the return, keep the shoulder blades stable",
                        "Avoid shrugging or thrusting the lower back"});
        add("罗马尼亚硬拉", "腘绳肌、臀大肌", "hamstrings, glutes",
                new String[]{"杠铃贴近大腿，膝微屈，背部保持中立", "屈髋向后下放，感受腘绳肌拉伸后伸髋站起",
                        "下放吸气、起身呼气，全程收核心", "避免弓背或膝盖过度弯曲"},
                new String[]{"Bar close to the thighs, knees slightly bent, neutral spine",
                        "Hinge back until the hamstrings stretch, then extend the hips to stand",
                        "Inhale down, exhale up, keep the core braced",
                        "Avoid rounding the back or over-bending the knees"});
        add("保加利亚分腿蹲", "股四头肌、臀大肌", "quads, glutes",
                new String[]{"后脚搭在凳上，前脚站稳，躯干略前倾", "屈膝下蹲至前腿大腿接近平行，膝盖对准脚尖",
                        "下蹲吸气、站起呼气，保持骨盆稳定", "避免前膝内扣或后腿借力过多"},
                new String[]{"Rear foot on a bench, front foot stable, slight forward lean",
                        "Descend until the front thigh is near parallel, knee over toes",
                        "Inhale down, exhale up, keep the pelvis stable",
                        "Avoid knee valgus or over-relying on the rear leg"});
        add("腿弯举", "腘绳肌", "hamstrings",
                new String[]{"调整器械使膝关节对准转轴，脚踝勾住滚垫", "向臀部方向弯举至最大收缩，缓慢回放",
                        "弯举呼气、回放吸气，避免借力", "避免髋部抬起或回放过快"},
                new String[]{"Align the knee with the machine pivot, ankles under the pad",
                        "Curl toward the glutes to peak contraction, then lower slowly",
                        "Exhale on the curl, inhale on the return, avoid momentum",
                        "Avoid lifting the hips or letting the weight drop fast"});
        add("侧平举", "三角肌中束", "lateral delts",
                new String[]{"站姿或坐姿，哑铃在身体两侧，肘微屈", "向两侧抬起至肩高，小指略高于拇指",
                        "抬起呼气、下放吸气，控制速度", "避免耸肩、甩动或抬过肩太高"},
                new String[]{"Stand or sit with dumbbells at the sides, elbows slightly bent",
                        "Raise out to shoulder height, pinky slightly higher than thumb",
                        "Exhale up, inhale down, control the tempo",
                        "Avoid shrugging, swinging, or lifting above shoulder height"});
        add("锤式弯举", "肱肌、肱桡肌", "brachialis, brachioradialis",
                new String[]{"双手对握哑铃，肘部贴近身体两侧", "弯举至前臂接近垂直，顶端停 1 秒",
                        "弯举呼气、下放吸气，控制离心", "避免身体摇摆或肘部前移"},
                new String[]{"Neutral grip, elbows close to the sides",
                        "Curl until the forearms are near vertical, pause at the top",
                        "Exhale up, inhale down, control the eccentric",
                        "Avoid swinging the body or letting the elbows drift forward"});
        add("绳索下压", "肱三头肌", "triceps",
                new String[]{"绳索调至高位，肘部固定在身体两侧", "向下压至手臂伸直，顶端稍作停顿",
                        "下压呼气、还原吸气，控制回放", "避免肘部外展或上身借力"},
                new String[]{"Cable at high position, elbows pinned to the sides",
                        "Press down until the arms are straight, pause at the bottom",
                        "Exhale on the press, inhale on the return, control the way up",
                        "Avoid elbows flaring or leaning on the weight"});
        add("悬垂举腿", "腹直肌、髂腰肌", "rectus abdominis, hip flexors",
                new String[]{"悬垂于单杠，肩胛骨下沉，身体稳定", "收腹抬腿至大腿接近水平或更高，缓慢下放",
                        "抬腿呼气、下放吸气，避免摆动", "避免借助惯性或腰部代偿"},
                new String[]{"Hang from the bar, shoulder blades down, body stable",
                        "Raise the legs until the thighs are near horizontal or higher, lower slowly",
                        "Exhale on the raise, inhale on the way down, avoid swinging",
                        "Avoid momentum or lower-back compensation"});
    }

    /** 是否收录了该动作的预置要领。 */
    public static boolean hasGuide(Exercise exercise) {
        return exercise != null && GUIDES.containsKey(exercise.getName());
    }

    /**
     * 返回用于界面展示的 Markdown 文本（目标肌群 / 协同肌群 / 动作要领）。
     * 未收录的动作返回基于目标肌群的通用建议。
     */
    public static String toMarkdown(Exercise exercise) {
        if (exercise == null) {
            return "";
        }
        LanguageManager lang = LanguageManager.getInstance();
        boolean zh = isChinese(lang);
        String colon = zh ? "：" : ": ";
        Guide guide = GUIDES.get(exercise.getName());
        StringBuilder sb = new StringBuilder();
        sb.append("## ").append(lang.getString("guide.section.muscles")).append("\n");
        sb.append("- ").append(lang.getString("guide.target")).append(colon)
                .append(exercise.getMuscleGroup().getDescription()).append("\n");
        if (guide != null) {
            sb.append("- ").append(lang.getString("guide.synergist")).append(colon)
                    .append(zh ? guide.synergyZh() : guide.synergyEn()).append("\n");
        }
        sb.append("\n## ").append(lang.getString("guide.section.cues")).append("\n");
        if (guide == null) {
            sb.append("- ").append(lang.getString("guide.fallback.intro")).append("\n");
            String[] tips = lang.getString("guide.fallback.tips").split("\\n");
            for (String tip : tips) {
                if (!tip.isBlank()) {
                    sb.append("- ").append(tip.trim()).append("\n");
                }
            }
            return sb.toString();
        }
        String[] cues = zh ? guide.cuesZh() : guide.cuesEn();
        String[] labels = {
                lang.getString("guide.cue.start"),
                lang.getString("guide.cue.trajectory"),
                lang.getString("guide.cue.breathing"),
                lang.getString("guide.cue.mistakes")
        };
        for (int i = 0; i < cues.length && i < labels.length; i++) {
            sb.append("- ").append(labels[i]).append(colon).append(cues[i]).append("\n");
        }
        return sb.toString();
    }

    private static boolean isChinese(LanguageManager languageManager) {
        return languageManager.getCurrentLanguage() == LanguageManager.Language.CHINESE;
    }
}
