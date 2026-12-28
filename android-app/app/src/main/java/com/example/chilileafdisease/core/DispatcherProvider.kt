package com.example.chilileafdisease.core

import kotlinx.coroutines.CoroutineDispatcher
import javax.inject.Inject
import javax.inject.Singleton

/**
 * Penyedia CoroutineDispatcher lintas-lapisan agar konkurensi dapat diuji secara deterministik.
 */
interface DispatcherProvider {
    val main: CoroutineDispatcher
    val default: CoroutineDispatcher
    val io: CoroutineDispatcher
}

@Singleton
class DefaultDispatcherProvider @Inject constructor(
    @param:MainDispatcher override val main: CoroutineDispatcher,
    @param:DefaultDispatcher override val default: CoroutineDispatcher,
    @param:IoDispatcher override val io: CoroutineDispatcher
) : DispatcherProvider
