package no.nav.klage.api

import tools.jackson.databind.JsonNode

/**
 * Compares the OpenAPI spec of klanke-mock with the spec of the real Klanke (klanke/openapi/klanke-rest.json), for
 * every endpoint in Klanke. The mock must accept every request Klanke accepts, and must only return what Klanke can
 * return. Extra endpoints in the mock (/mock-data) and differences in names of schemas are ignored.
 */
object KlankeContract {
    private enum class Direction { REQUEST, RESPONSE }

    private class Schema(
        val spec: JsonNode,
        unresolved: JsonNode,
    ) {
        val node: JsonNode =
            unresolved.path($$"$ref").asString(null)?.let { spec.at(it.removePrefix("#")) } ?: unresolved

        val isMissing: Boolean get() = node.isMissingNode
        val types: Set<String> = typeNames().filterNot { it == "null" }.toSet()
        val nullable: Boolean = "null" in typeNames()
        val format: String? = node.path("format").asString(null)
        val enum: Set<String> =
            node
                .path("enum")
                .values()
                .mapNotNull { it.asString(null) }
                .toSet()
        val required: Set<String> =
            node
                .path("required")
                .values()
                .map { it.asString() }
                .toSet()
        val properties: Map<String, Schema> =
            node.path("properties").properties().associate { (name, schema) ->
                name to
                    Schema(spec = spec, unresolved = schema)
            }
        val items: Schema get() = Schema(spec = spec, unresolved = node.path("items"))

        private fun typeNames(): List<String> =
            node.path("type").let { type -> if (type.isArray) type.values().map { it.asString() } else listOfNotNull(type.asString(null)) }
    }

    fun mismatches(
        klanke: JsonNode,
        mock: JsonNode,
    ): List<String> {
        val result = mutableListOf<String>()

        klanke.path("paths").properties().forEach { (path, operations) ->
            operations.properties().forEach { (method, klankeOperation) ->
                val endpoint = "${method.uppercase()} $path"
                val mockOperation = mock.path("paths").path(path).path(method)
                if (mockOperation.isMissingNode) {
                    result += "$endpoint: missing in klanke-mock"
                } else {
                    val klankeParameters = parameterNames(klankeOperation)
                    val mockParameters = parameterNames(mockOperation)
                    if (klankeParameters != mockParameters) {
                        result += "$endpoint: parameters $mockParameters in klanke-mock, $klankeParameters in Klanke"
                    }

                    compare(
                        klanke = Schema(spec = klanke, unresolved = requestSchema(klankeOperation)),
                        mock = Schema(spec = mock, unresolved = requestSchema(mockOperation)),
                        direction = Direction.REQUEST,
                        where = "$endpoint request",
                        result = result,
                    )

                    val klankeResponse = Schema(spec = klanke, unresolved = responseSchema(klankeOperation))
                    if (!klankeResponse.isMissing) {
                        compare(
                            klanke = klankeResponse,
                            mock = Schema(spec = mock, unresolved = responseSchema(mockOperation)),
                            direction = Direction.RESPONSE,
                            where = "$endpoint response",
                            result = result,
                        )
                    }
                }
            }
        }

        return result
    }

    private fun parameterNames(operation: JsonNode): Set<String> =
        operation
            .path("parameters")
            .values()
            .map {
                it.path("name").asString()
            }.toSet()

    private fun requestSchema(operation: JsonNode): JsonNode = firstContentSchema(operation.path("requestBody").path("content"))

    private fun responseSchema(operation: JsonNode): JsonNode = firstContentSchema(operation.path("responses").path("200").path("content"))

    private fun firstContentSchema(content: JsonNode): JsonNode =
        content
            .properties()
            .firstOrNull()
            ?.value
            ?.path("schema") ?: content.path("schema")

    @Suppress("CyclomaticComplexMethod")
    private fun compare(
        klanke: Schema,
        mock: Schema,
        direction: Direction,
        where: String,
        result: MutableList<String>,
    ) {
        when {
            klanke.isMissing && mock.isMissing -> {
                return
            }

            klanke.isMissing || mock.isMissing -> {
                result += "$where: ${if (mock.isMissing) "missing" else "not expected"} in klanke-mock"
                return
            }

            klanke.types != mock.types -> {
                result += "$where: type ${mock.types} in klanke-mock, ${klanke.types} in Klanke"
                return
            }
        }

        if (klanke.format != mock.format) {
            result += "$where: format ${mock.format} in klanke-mock, ${klanke.format} in Klanke"
        }

        when (direction) {
            Direction.REQUEST -> {
                if (klanke.nullable && !mock.nullable) result += "$where: null is accepted by Klanke, not by klanke-mock"
                (klanke.enum - mock.enum).takeIf { it.isNotEmpty() }?.let { result += "$where: klanke-mock does not accept $it" }
                (mock.required - klanke.required).forEach { result += "$where.$it: required in klanke-mock, not in Klanke" }
            }

            Direction.RESPONSE -> {
                if (mock.nullable && !klanke.nullable) result += "$where: klanke-mock can return null, Klanke cannot"
                (mock.enum - klanke.enum).takeIf { it.isNotEmpty() }?.let { result += "$where: klanke-mock can return $it, Klanke cannot" }
                (klanke.required - mock.required).forEach { result += "$where.$it: always sent by Klanke, not by klanke-mock" }
            }
        }

        if ("array" in klanke.types) {
            compare(klanke = klanke.items, mock = mock.items, direction = direction, where = "$where[]", result = result)
        }

        klanke.properties.forEach { (name, klankeProperty) ->
            val mockProperty = mock.properties[name]
            if (mockProperty == null) {
                result += "$where.$name: missing in klanke-mock"
            } else {
                compare(klanke = klankeProperty, mock = mockProperty, direction = direction, where = "$where.$name", result = result)
            }
        }
    }
}
