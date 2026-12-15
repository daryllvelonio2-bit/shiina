package com.example.shiina.settings

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * JVM tests for the list arithmetic behind ProviderStore.save/delete. The
 * SharedPreferences halves need Android, but the ordering and the
 * case-insensitive name matching are pure and covered here.
 */
class ProviderStoreTest {

    private fun nim(name: String = "NVIDIA NIM") = StoredProvider(
        name = name,
        baseUrl = ProviderModelFactory.NVIDIA_NIM_BASE_URL,
        apiKey = "nvapi-x",
        models = listOf("meta/llama-3.3-70b-instruct"),
        kind = ProviderModelFactory.KIND_NVIDIA_NIM,
    )

    @Test
    fun upsertAppendsNewProvidersAndKeepsTheirOrder() {
        val one = upsertProvider(emptyList(), nim())
        assertEquals(listOf("NVIDIA NIM"), one.map { it.name })

        val two = upsertProvider(one, nim("Work"))
        assertEquals(listOf("NVIDIA NIM", "Work"), two.map { it.name })
    }

    @Test
    fun upsertReplacesByNameCaseInsensitively() {
        val two = upsertProvider(upsertProvider(emptyList(), nim()), nim("Work"))
        val edited = two.last().copy(models = listOf("deepseek-ai/deepseek-v3.2"))

        val next = upsertProvider(two, edited.copy(name = "work"))
        assertEquals(listOf("NVIDIA NIM", "work"), next.map { it.name })
        assertEquals(listOf("deepseek-ai/deepseek-v3.2"), next.last().models)
    }

    @Test
    fun removeDropsTheMatchingNameOnly() {
        val two = upsertProvider(upsertProvider(emptyList(), nim()), nim("Work"))

        assertEquals(listOf("Work"), removeProvider(two, "NVIDIA NIM").map { it.name })
        assertEquals(listOf("NVIDIA NIM"), removeProvider(two, "work").map { it.name })
        assertEquals(2, removeProvider(two, "Missing").size)
    }

    @Test
    fun removeAllLeavesTheListEmpty() {
        val two = upsertProvider(upsertProvider(emptyList(), nim()), nim("Work"))
        assertTrue(removeProvider(removeProvider(two, "NVIDIA NIM"), "Work").isEmpty())
    }
}
