package com.ibfix.ifbbb.engine

import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import kotlinx.serialization.json.long
import java.io.File

/** shared/testvectors/v2.json (path passed by Gradle as system property "ifbbb.vectors"). */
object Vectors {
    val root: JsonObject by lazy {
        val path = System.getProperty("ifbbb.vectors") ?: "../../shared/testvectors/v2.json"
        Json.parseToJsonElement(File(path).readText()).jsonObject
    }
    val now: Long get() = root["now"]!!.jsonPrimitive.long
    fun key(name: String): KeyPair25519 {
        val k = root["keys"]!!.jsonObject[name]!!.jsonObject
        return KeyPair25519(k["priv"]!!.jsonPrimitive.content, k["pub"]!!.jsonPrimitive.content)
    }
    fun kid(name: String) = root["kids"]!!.jsonObject[name]!!.jsonPrimitive.content
    val vectors: JsonObject get() = root["vectors"]!!.jsonObject
    fun wire(name: String) = vectors[name]!!.jsonObject["wire"]!!.jsonPrimitive.content
}
