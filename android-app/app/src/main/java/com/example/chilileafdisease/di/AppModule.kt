package com.example.chilileafdisease.di

import android.content.Context
import com.example.chilileafdisease.AbstainPolicy
import com.example.chilileafdisease.ChiliLeafClassifier
import com.example.chilileafdisease.HistoryRepository
import com.example.chilileafdisease.LeafClassifierEngine
import dagger.Module
import dagger.Provides
import dagger.hilt.InstallIn
import dagger.hilt.android.qualifiers.ApplicationContext
import dagger.hilt.components.SingletonComponent
import javax.inject.Singleton

/**
 * Modul Hilt DI produksi untuk menyediakan repository riwayat, kebijakan abstain,
 * dan factory classifier secara lazy agar unit test JVM tetap bebas dari interpreter native.
 */
@Module
@InstallIn(SingletonComponent::class)
object AppModule {

    @Provides
    @Singleton
    fun provideHistoryRepository(
        @ApplicationContext context: Context
    ): HistoryRepository = HistoryRepository.create(context)

    @Provides
    @Singleton
    fun provideAbstainPolicy(): AbstainPolicy = AbstainPolicy

    @Provides
    @Singleton
    fun provideClassifierFactory(): (Context) -> LeafClassifierEngine = { ctx ->
        ChiliLeafClassifier(ctx)
    }
}
