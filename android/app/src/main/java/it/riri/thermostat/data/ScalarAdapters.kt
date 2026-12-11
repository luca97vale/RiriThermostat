package it.riri.thermostat.data

import com.apollographql.apollo.api.Adapter
import com.apollographql.apollo.api.CustomScalarAdapters
import com.apollographql.apollo.api.json.JsonReader
import com.apollographql.apollo.api.json.JsonWriter
import java.time.LocalDate
import java.time.LocalTime
import java.time.OffsetDateTime
import java.time.format.DateTimeFormatter

/** Pure parse/format helpers, kept separate from the Apollo adapters so they are trivially unit-testable. */
object ScalarCodec {
    private val timeOutput: DateTimeFormatter = DateTimeFormatter.ofPattern("HH:mm:ss")

    fun parseDateTime(text: String): OffsetDateTime = OffsetDateTime.parse(text)

    fun formatDateTime(value: OffsetDateTime): String = value.format(DateTimeFormatter.ISO_OFFSET_DATE_TIME)

    fun parseDate(text: String): LocalDate = LocalDate.parse(text)

    fun formatDate(value: LocalDate): String = value.format(DateTimeFormatter.ISO_LOCAL_DATE)

    /** Accepts both "HH:MM" and "HH:MM:SS" (with optional fraction). */
    fun parseTime(text: String): LocalTime = LocalTime.parse(text)

    fun formatTime(value: LocalTime): String = value.format(timeOutput)
}

object DateTimeAdapter : Adapter<OffsetDateTime> {
    override fun fromJson(reader: JsonReader, customScalarAdapters: CustomScalarAdapters): OffsetDateTime =
        ScalarCodec.parseDateTime(reader.nextString()!!)

    override fun toJson(writer: JsonWriter, customScalarAdapters: CustomScalarAdapters, value: OffsetDateTime) {
        writer.value(ScalarCodec.formatDateTime(value))
    }
}

object DateAdapter : Adapter<LocalDate> {
    override fun fromJson(reader: JsonReader, customScalarAdapters: CustomScalarAdapters): LocalDate =
        ScalarCodec.parseDate(reader.nextString()!!)

    override fun toJson(writer: JsonWriter, customScalarAdapters: CustomScalarAdapters, value: LocalDate) {
        writer.value(ScalarCodec.formatDate(value))
    }
}

object TimeAdapter : Adapter<LocalTime> {
    override fun fromJson(reader: JsonReader, customScalarAdapters: CustomScalarAdapters): LocalTime =
        ScalarCodec.parseTime(reader.nextString()!!)

    override fun toJson(writer: JsonWriter, customScalarAdapters: CustomScalarAdapters, value: LocalTime) {
        writer.value(ScalarCodec.formatTime(value))
    }
}
