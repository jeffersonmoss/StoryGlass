package com.storyglass.narration.models

import android.content.Context
import com.storyglass.narration.providers.Provider
import com.storyglass.narration.providers.ProviderFailureKind
import com.storyglass.narration.providers.ProviderPipelineException
import java.util.UUID
import org.json.JSONArray
import org.json.JSONObject

enum class ModelCapability { CHAT_COMPLETIONS, GENERATE_CONTENT, UNAVAILABLE }

data class ModelDefinition(
    val id: String,
    val label: String,
    val publicId: String,
    val provider: Provider,
    val builtIn: Boolean,
    val capability: ModelCapability = ModelCapability.UNAVAILABLE,
    val capabilityVersion: String = ""
)

class ValidatedModelRoute internal constructor(val provider: Provider, val publicId: String, val capabilityVersion: String)

object ModelCompatibility {
    const val OPENROUTER_VERSION = "openrouter-chat-v1"
    const val GEMINI_VERSION = "gemini-generate-content-v1beta"
    const val DEEPSEEK_VERSION = "deepseek-chat-v1"

    fun validate(model: ModelDefinition): ValidatedModelRoute {
        val compatible = when (model.provider) {
            Provider.OPENROUTER -> model.capability == ModelCapability.CHAT_COMPLETIONS && model.capabilityVersion == OPENROUTER_VERSION
            Provider.GEMINI -> model.capability == ModelCapability.GENERATE_CONTENT && model.capabilityVersion == GEMINI_VERSION
            Provider.DEEPSEEK -> model.builtIn && model.publicId == BuiltInModels.DEEPSEEK.publicId &&
                model.capability == ModelCapability.CHAT_COMPLETIONS && model.capabilityVersion == DEEPSEEK_VERSION
        }
        if (!compatible) throw ProviderPipelineException(ProviderFailureKind.UNAVAILABLE)
        return ValidatedModelRoute(model.provider, BuiltInModels.routedPublicId(model), model.capabilityVersion)
    }
}

object BuiltInModels {
    const val OPENROUTER_FLASH = "~deepseek/deepseek-flash-latest"
    const val DIRECT_FLASH = "deepseek-flash"
    val OPENROUTER = ModelDefinition("builtin-openrouter", "DeepSeek Flash via OpenRouter", OPENROUTER_FLASH, Provider.OPENROUTER,
        true, ModelCapability.CHAT_COMPLETIONS, ModelCompatibility.OPENROUTER_VERSION)
    val GEMINI = ModelDefinition("builtin-gemini", "Gemini 3.5 Flash Lite", "gemini-3.5-flash-lite", Provider.GEMINI,
        true, ModelCapability.GENERATE_CONTENT, ModelCompatibility.GEMINI_VERSION)
    val DEEPSEEK = ModelDefinition("builtin-deepseek", "DeepSeek Flash direct", DIRECT_FLASH, Provider.DEEPSEEK,
        true, ModelCapability.CHAT_COMPLETIONS, ModelCompatibility.DEEPSEEK_VERSION)
    val all = listOf(OPENROUTER, GEMINI, DEEPSEEK)

    fun routedPublicId(model: ModelDefinition): String = when (model.provider) {
        Provider.OPENROUTER -> {
            val base = if (model.publicId == OPENROUTER_FLASH) OPENROUTER_FLASH else canonicalOpenRouterBase(model.publicId)
            "$base:nitro"
        }
        Provider.GEMINI, Provider.DEEPSEEK -> model.publicId.also { require(it.isNotBlank() && ':' !in it) }
    }

    internal fun canonicalOpenRouterBase(value: String): String = value.trim().also {
        require(it.matches(Regex("[A-Za-z0-9._-]+/[A-Za-z0-9._-]+"))) { "OpenRouter model variants are not accepted" }
    }
}

class ModelRegistry(context: Context) {
    private val file = context.noBackupFilesDir.resolve("custom_models.json")
    fun all(): List<ModelDefinition> = BuiltInModels.all + read()

    fun create(label: String, publicId: String, provider: Provider): ModelDefinition =
        createStored(label, publicId, provider, ModelCapability.UNAVAILABLE, "")

    fun createValidated(
        label: String,
        publicId: String,
        provider: Provider,
        capability: ModelCapability,
        capabilityVersion: String
    ): ModelDefinition {
        val model = createStored(label, publicId, provider, capability, capabilityVersion)
        runCatching { ModelCompatibility.validate(model) }.getOrElse {
            write(read().filterNot { it.id == model.id })
            throw it
        }
        return model
    }

    fun update(id: String, label: String, publicId: String): ModelDefinition {
        require(id !in BuiltInModels.all.map { it.id }) { "Built-in models are immutable" }
        val current = read().firstOrNull { it.id == id } ?: error("Custom model not found")
        val changed = current.copy(label = label.trim().required(), publicId = normalize(publicId, current.provider))
        write(read().map { if (it.id == id) changed else it }); return changed
    }

    fun delete(id: String) {
        require(id !in BuiltInModels.all.map { it.id }) { "Built-in models are immutable" }
        write(read().filterNot { it.id == id })
    }

    private fun createStored(label: String, publicId: String, provider: Provider, capability: ModelCapability, capabilityVersion: String): ModelDefinition {
        val model = ModelDefinition(UUID.randomUUID().toString(), label.trim().required(), normalize(publicId, provider), provider,
            false, capability, capabilityVersion)
        write(read() + model)
        return model
    }

    private fun normalize(id: String, provider: Provider): String = id.trim().required().let {
        when (provider) {
            Provider.OPENROUTER -> BuiltInModels.canonicalOpenRouterBase(it)
            Provider.GEMINI, Provider.DEEPSEEK -> it.also { value -> require(':' !in value) { "Model variants are not accepted" } }
        }
    }

    private fun String.required() = also { require(isNotBlank()) }
    private fun read(): List<ModelDefinition> = if (!file.isFile) emptyList() else JSONArray(file.readText()).let { array ->
        (0 until array.length()).map { array.getJSONObject(it).let { json ->
            ModelDefinition(json.getString("id"), json.getString("label"), json.getString("publicId"),
                Provider.valueOf(json.getString("provider")), false,
                runCatching { ModelCapability.valueOf(json.optString("capability")) }.getOrDefault(ModelCapability.UNAVAILABLE),
                json.optString("capabilityVersion"))
        } }
    }

    private fun write(models: List<ModelDefinition>) {
        val array = JSONArray()
        models.forEach { model -> array.put(JSONObject().put("id", model.id).put("label", model.label)
            .put("publicId", model.publicId).put("provider", model.provider.name)
            .put("capability", model.capability.name).put("capabilityVersion", model.capabilityVersion)) }
        file.writeText(array.toString())
    }
}
