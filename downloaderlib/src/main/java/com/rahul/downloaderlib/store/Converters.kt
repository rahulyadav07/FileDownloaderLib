package com.rahul.downloaderlib.store

import androidx.room.TypeConverter
import org.json.JSONObject

internal class Converters {
    @TypeConverter
    fun headersToJson(headers: Map<String, String>): String = JSONObject(headers).toString()

    @TypeConverter
    fun jsonToHeaders(json: String): Map<String, String> {
        val obj = JSONObject(json)
        return buildMap { obj.keys().forEach { key -> put(key, obj.getString(key)) } }
    }
}
