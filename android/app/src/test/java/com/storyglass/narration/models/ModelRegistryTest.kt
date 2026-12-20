package com.storyglass.narration.models

import androidx.test.core.app.ApplicationProvider
import com.storyglass.narration.providers.Provider
import org.junit.Assert.*
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner

@RunWith(RobolectricTestRunner::class)
class ModelRegistryTest {
    private lateinit var registry: ModelRegistry
    @Before fun setup() { val context = ApplicationProvider.getApplicationContext<android.content.Context>(); context.noBackupFilesDir.resolve("custom_models.json").delete(); registry = ModelRegistry(context) }
    @Test fun `authoritative builtins exact and immutable`() {
        assertEquals("~deepseek/deepseek-flash-latest", BuiltInModels.OPENROUTER.publicId); assertEquals("gemini-3.5-flash-lite", BuiltInModels.GEMINI.publicId)
        assertThrows(IllegalArgumentException::class.java) { registry.delete(BuiltInModels.OPENROUTER.id) }
        assertThrows(IllegalArgumentException::class.java) { registry.update(BuiltInModels.GEMINI.id, "x", "y") }
    }
    @Test fun `OpenRouter routing adds exactly one nitro and rejects supplied variants`() {
        assertEquals("~deepseek/deepseek-flash-latest:nitro", BuiltInModels.routedPublicId(BuiltInModels.OPENROUTER))
        assertThrows(IllegalArgumentException::class.java) { registry.create("Fake", "vendor/fake:nitro", Provider.OPENROUTER) }
        val model = registry.createValidated("Fake", "vendor/fake", Provider.OPENROUTER,
            ModelCapability.CHAT_COMPLETIONS, ModelCompatibility.OPENROUTER_VERSION)
        assertEquals("vendor/fake:nitro", ModelCompatibility.validate(model).publicId)
    }
    @Test fun `custom CRUD retains immutable explicit provider`() {
        val created = registry.create("One", "models/fake-one", Provider.GEMINI)
        assertEquals(ModelCapability.UNAVAILABLE, created.capability)
        val updated = registry.update(created.id, "Two", "models/fake-two")
        assertEquals(Provider.GEMINI, updated.provider); assertEquals("Two", updated.label); assertEquals("models/fake-two", updated.publicId)
        registry.delete(created.id); assertEquals(BuiltInModels.all, registry.all())
    }
}
