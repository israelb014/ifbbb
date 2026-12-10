package com.ibfix.ifbbb.data

import android.content.Context
import kotlinx.serialization.json.*

/** Parsed shared/catalog.json + icons.json + templates.json (copied into assets at build time). */
data class Category(val id: String, val label: String, val color: Long, val icon: String)
data class FieldDef(
    val key: String, val label: String, val type: String,
    val default: String = "", val optional: Boolean = false, val ingredients: Boolean = false,
    val options: List<Pair<String, String>> = emptyList(), val showIf: String? = null,
) {
    /** showIf syntax: "key=value" or "key!=value" */
    fun visible(params: Map<String, String>, defaults: Map<String, String>): Boolean {
        val s = showIf ?: return true
        val neg = s.contains("!=")
        val (k, v) = s.split(if (neg) "!=" else "=", limit = 2)
        val cur = params[k] ?: defaults[k] ?: ""
        return if (neg) cur != v else cur == v
    }
}
data class ItemDef(
    val id: String, val cat: String, val label: String, val desc: String,
    val where: String, // "phone" | "cloud" (actions: "phone"; ntfy_push has cloud=true)
    val fields: List<FieldDef>, val ingredients: List<Pair<String, String>>,
    val permissions: List<String>, val cloudCapable: Boolean,
) {
    val defaults: Map<String, String> get() = fields.associate { it.key to it.default }
}
data class Template(val id: String, val name: String, val desc: String, val rule: Rule)

object Catalog {
    lateinit var categories: List<Category>; private set
    lateinit var triggers: List<ItemDef>; private set
    lateinit var actions: List<ItemDef>; private set
    lateinit var icons: Map<String, String>; private set
    lateinit var templates: List<Template>; private set
    lateinit var permissionLabels: Map<String, String>; private set
    private var loaded = false

    @Synchronized
    fun load(ctx: Context) {
        if (loaded) return
        fun read(n: String) = ctx.assets.open(n).bufferedReader().use { it.readText() }
        val root = Json.parseToJsonElement(read("catalog.json")).jsonObject
        categories = root["categories"]!!.jsonArray.map {
            val o = it.jsonObject
            Category(o.s("id"), o.s("label"), parseColor(o.s("color")), o.s("icon"))
        }
        triggers = root["triggers"]!!.jsonArray.map { item(it.jsonObject, isAction = false) }
        actions = root["actions"]!!.jsonArray.map { item(it.jsonObject, isAction = true) }
        permissionLabels = root["permissionLabels"]!!.jsonObject.mapValues { it.value.jsonPrimitive.content }
        icons = Json.parseToJsonElement(read("icons.json")).jsonObject
            .filterKeys { it != "_" }.mapValues { it.value.jsonPrimitive.content }
        templates = Json.parseToJsonElement(read("templates.json")).jsonObject["templates"]!!.jsonArray.map {
            val o = it.jsonObject
            val r = o["rule"]!!.jsonObject
            Template(o.s("id"), o.s("name"), o.s("desc"), IfJson.decodeFromJsonElement(Rule.serializer(),
                buildJsonObject {
                    r.forEach { (k, v) -> put(k, v) }
                    put("id", java.util.UUID.randomUUID().toString())
                }))
        }
        loaded = true
    }

    private fun JsonObject.s(k: String) = this[k]?.jsonPrimitive?.content ?: ""
    private fun parseColor(hex: String): Long = 0xFF000000L or hex.removePrefix("#").toLong(16)

    private fun item(o: JsonObject, isAction: Boolean): ItemDef = ItemDef(
        id = o.s("id"), cat = o.s("cat"), label = o.s("label"), desc = o.s("desc"),
        where = if (isAction) "phone" else o.s("where"),
        fields = (o["fields"] as? JsonArray ?: JsonArray(emptyList())).map { f ->
            val fo = f.jsonObject
            FieldDef(
                key = fo.s("key"), label = fo.s("label"), type = fo.s("type"), default = fo.s("default"),
                optional = fo["optional"]?.jsonPrimitive?.boolean ?: false,
                ingredients = fo["ingredients"]?.jsonPrimitive?.boolean ?: false,
                options = (fo["options"] as? JsonArray)?.map { p -> p.jsonArray[0].jsonPrimitive.content to p.jsonArray[1].jsonPrimitive.content } ?: emptyList(),
                showIf = fo["showIf"]?.jsonPrimitive?.content,
            )
        },
        ingredients = (o["ingredients"] as? JsonArray)?.map { p -> p.jsonArray[0].jsonPrimitive.content to p.jsonArray[1].jsonPrimitive.content } ?: emptyList(),
        permissions = (o["permissions"] as? JsonArray)?.map { it.jsonPrimitive.content } ?: emptyList(),
        cloudCapable = o["cloud"]?.jsonPrimitive?.boolean ?: false,
    )

    fun trigger(id: String) = triggers.firstOrNull { it.id == id }
    fun action(id: String) = actions.firstOrNull { it.id == id }
    fun category(id: String) = categories.first { it.id == id }
    fun isCloudTrigger(id: String) = trigger(id)?.where == "cloud"

    /** Replace {{name}} with ingredient values; unknown -> "". */
    fun fill(text: String, ingredients: Map<String, String>): String =
        Regex("\\{\\{\\s*([a-zA-Z0-9_]+)\\s*\\}\\}").replace(text) { ingredients[it.groupValues[1]] ?: "" }
}
