package com.nativerpc.core

/** Marks a NativeRPC service for generated registration. */
@Target(AnnotationTarget.CLASS)
@Retention(AnnotationRetention.RUNTIME)
annotation class RPCServiceRegister(
    val value: String,
    val connections: Array<NativeRPCConnectionType> = [],
)
