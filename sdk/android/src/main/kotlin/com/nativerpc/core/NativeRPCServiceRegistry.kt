package com.nativerpc.core

/** KSP 生成的模块注册表，供宿主在编译期聚合。 */
interface NativeRPCServiceRegistry {
    fun registerAll()
}

/** 标记宿主聚合入口；生成的注册表包含当前模块及其依赖模块。 */
@Target(AnnotationTarget.CLASS)
@Retention(AnnotationRetention.SOURCE)
annotation class RPCServiceRegistryRoot
