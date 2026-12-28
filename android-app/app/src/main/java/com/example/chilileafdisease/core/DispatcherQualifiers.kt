package com.example.chilileafdisease.core

import javax.inject.Qualifier

/**
 * Qualifier dispatcher CPU untuk pekerjaan komputasi/inferensi ML.
 */
@Qualifier
@Retention(AnnotationRetention.BINARY)
annotation class DefaultDispatcher

/**
 * Qualifier dispatcher I/O untuk akses disk, gambar, dan penyimpanan lokal.
 */
@Qualifier
@Retention(AnnotationRetention.BINARY)
annotation class IoDispatcher

/**
 * Qualifier dispatcher Main untuk pembaruan state UI.
 */
@Qualifier
@Retention(AnnotationRetention.BINARY)
annotation class MainDispatcher
