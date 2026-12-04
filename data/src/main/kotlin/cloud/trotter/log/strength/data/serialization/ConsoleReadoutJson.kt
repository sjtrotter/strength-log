package cloud.trotter.log.strength.data.serialization

import cloud.trotter.log.strength.domain.model.ConsoleReadout
import cloud.trotter.log.strength.domain.model.CustomNumber
import cloud.trotter.log.strength.domain.model.MachineNumber
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.doubleOrNull

@Serializable
private data class CustomNumberDto(val name: String, val value: Double)

@Serializable
private data class ConsoleReadoutDto(
    val v: Int,
    val planned: Boolean = false,
    val totalMetres: Int? = null,
    val steps: Int? = null,
    val stepsEstimated: Boolean = false,
    val numbers: Map<String, JsonElement> = emptyMap(),
    val custom: List<CustomNumberDto> = emptyList(),
)

/** Unknown fields and future number names are ignored; malformed known values are rejected. */
object ConsoleReadoutJson {
    fun encode(console: ConsoleReadout): String = SetJson.encode(ConsoleReadoutDto.serializer(), ConsoleReadoutDto(
        v = 1, planned = console.planned, totalMetres = console.totalMetres, steps = console.steps,
        stepsEstimated = console.stepsEstimated, numbers = console.numbers.map { (key, value) -> key.name to JsonPrimitive(value) }.toMap(),
        custom = console.custom.map { CustomNumberDto(it.name, it.value) },
    ))

    fun decode(text: String): ConsoleReadout {
        val dto = SetJson.decode(ConsoleReadoutDto.serializer(), text)
        require(dto.v == 1) { "unsupported console version" }
        return ConsoleReadout(dto.planned, dto.totalMetres, dto.steps, dto.stepsEstimated,
            dto.numbers.mapNotNull { (key, value) -> MachineNumber.entries.firstOrNull { it.name == key }?.let { it to requireNotNull((value as? JsonPrimitive)?.doubleOrNull) } }.toMap(),
            dto.custom.map { CustomNumber(it.name, it.value) })
    }
}
