package intelligence;

import java.util.Optional;

/**
 * 动作元数据查询端口：供 EX-01 动作库后续实现；本包只依赖该接口，不依赖具体存储。
 */
public interface ExerciseMetaPort {

    /** 按动作名称查询元数据；未收录时返回 Optional.empty()，不要伪造默认肌群/器械。 */
    Optional<ExerciseMeta> find(String exerciseName);
}
