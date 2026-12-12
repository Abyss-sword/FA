package domain.exercise;

/** 动作来源：内置目录 / 用户自建 / 导入。未知来源不猜测，导入时必须显式指定。 */
public enum ExerciseSource {
    BUILTIN,
    USER,
    IMPORT
}
