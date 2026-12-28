package com.example.chilileafdisease.di

import com.example.chilileafdisease.core.AndroidAppLogger
import com.example.chilileafdisease.core.AppLogger
import com.example.chilileafdisease.core.DefaultDispatcher
import com.example.chilileafdisease.core.DefaultDispatcherProvider
import com.example.chilileafdisease.core.DispatcherProvider
import com.example.chilileafdisease.core.IoDispatcher
import com.example.chilileafdisease.core.MainDispatcher
import com.example.chilileafdisease.data.HistoryRepository
import com.example.chilileafdisease.data.ImageRepository
import com.example.chilileafdisease.domain.AbstainPolicy
import com.example.chilileafdisease.domain.CameraPhotoStorage
import com.example.chilileafdisease.domain.HistoryStore
import com.example.chilileafdisease.domain.ImageSourceReader
import com.example.chilileafdisease.domain.LeafClassifierEngine
import com.example.chilileafdisease.ml.ChiliLeafClassifier
import dagger.Binds
import dagger.Module
import dagger.Provides
import dagger.hilt.InstallIn
import dagger.hilt.components.SingletonComponent
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.Dispatchers
import javax.inject.Singleton

/**
 * Modul Hilt penyedia dispatcher ber-qualifier (`@DefaultDispatcher`, `@IoDispatcher`, `@MainDispatcher`)
 * dan kebijakan domain statis (`AbstainPolicy`).
 */
@Module
@InstallIn(SingletonComponent::class)
object DispatcherModule {

    @Provides
    @DefaultDispatcher
    fun provideDefaultDispatcher(): CoroutineDispatcher = Dispatchers.Default

    @Provides
    @IoDispatcher
    fun provideIoDispatcher(): CoroutineDispatcher = Dispatchers.IO

    @Provides
    @MainDispatcher
    fun provideMainDispatcher(): CoroutineDispatcher = Dispatchers.Main

    @Provides
    @Singleton
    fun provideAbstainPolicy(): AbstainPolicy = AbstainPolicy
}

/**
 * Modul Hilt `@Binds` untuk mengikat 100% antarmuka `domain/` dan `core/`
 * ke implementasi `@Inject constructor` di `data/`, `ml/`, dan `core/`.
 */
@Module
@InstallIn(SingletonComponent::class)
abstract class BindingsModule {

    @Binds
    @Singleton
    abstract fun bindHistoryStore(impl: HistoryRepository): HistoryStore

    @Binds
    @Singleton
    abstract fun bindImageSourceReader(impl: ImageRepository): ImageSourceReader

    @Binds
    @Singleton
    abstract fun bindCameraPhotoStorage(impl: ImageRepository): CameraPhotoStorage

    @Binds
    @Singleton
    abstract fun bindLeafClassifierEngine(impl: ChiliLeafClassifier): LeafClassifierEngine

    @Binds
    @Singleton
    abstract fun bindDispatcherProvider(impl: DefaultDispatcherProvider): DispatcherProvider

    @Binds
    @Singleton
    abstract fun bindAppLogger(impl: AndroidAppLogger): AppLogger
}
