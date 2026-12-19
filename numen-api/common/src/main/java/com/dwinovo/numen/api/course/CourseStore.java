package com.dwinovo.numen.api.course;

import java.util.UUID;
import java.util.concurrent.CompletableFuture;

/**
 * 课程状态存储。提交成功才算生效；失败时保留旧状态并返回 false（调用方暂停推进，不发下一课通知）。
 */
public interface CourseStore {

    /** 读一只同伴的状态；没有文件返回 empty。 */
    CompletableFuture<java.util.Optional<CourseState>> load(String worldKey, UUID companion);

    /** 原子提交整份状态。只有返回 true 才表示已经可靠落盘。 */
    CompletableFuture<Boolean> save(CourseState state);
}
