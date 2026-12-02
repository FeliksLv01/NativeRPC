package com.nativerpc.core

import java.util.concurrent.atomic.AtomicReference

/**
 * 成功响应写回调用端后才能执行的一次性动作。
 *
 * connection 负责在确认响应已写入 JS 后调用 [executeOnce]；如果连接提前关闭，必须调用 [discard]。
 */
class NativeRPCPostResponseAction(
    private val action: () -> Unit,
) {
    private val state = AtomicReference(State.PENDING)

    /** 最多执行一次；返回 action 自身抛出的异常，已执行或已丢弃时返回 null。 */
    fun executeOnce(): Throwable? {
        if (!state.compareAndSet(State.PENDING, State.EXECUTED)) {
            return null
        }
        return runCatching(action).exceptionOrNull()
    }

    /** 连接未完成回包就关闭时丢弃 action，避免失去调用端后仍执行页面跳转。 */
    fun discard() {
        state.compareAndSet(State.PENDING, State.DISCARDED)
    }

    private enum class State {
        PENDING,
        EXECUTED,
        DISCARDED,
    }
}
