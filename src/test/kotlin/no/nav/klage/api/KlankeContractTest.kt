package no.nav.klage.api

import org.assertj.core.api.Assertions.assertThat
import org.junit.jupiter.api.Test
import tools.jackson.databind.JsonNode
import tools.jackson.databind.json.JsonMapper

class KlankeContractTest {
    private val jsonMapper = JsonMapper.builder().build()

    private fun spec(
        inputSchema: String,
        outputSchema: String = """{ "type": "string", "enum": ["A", "B"] }""",
        path: String = "/rest/saker",
    ): JsonNode =
        jsonMapper.readTree(
            """
            {
              "paths": {
                "$path": {
                  "post": {
                    "requestBody": { "content": { "application/json": { "schema": { "${'$'}ref": "#/components/schemas/Input" } } } },
                    "responses": { "200": { "content": { "*/*": { "schema": $outputSchema } } } }
                  }
                }
              },
              "components": { "schemas": { "Input": $inputSchema } }
            }
            """.trimIndent(),
        )

    private val klankeInput =
        """
        {
          "type": "object",
          "properties": {
            "fnr": { "type": "string" },
            "frist": { "type": ["string", "null"], "format": "date" },
            "sakstyper": { "type": "array", "items": { "type": "string", "enum": ["ANKE", "KLAGE"] } }
          },
          "required": ["fnr", "sakstyper"]
        }
        """.trimIndent()

    @Test
    fun `identical specs have no mismatches`() {
        assertThat(KlankeContract.mismatches(klanke = spec(klankeInput), mock = spec(klankeInput))).isEmpty()
    }

    @Test
    fun `finds endpoints missing in the mock`() {
        assertThat(KlankeContract.mismatches(klanke = spec(klankeInput), mock = spec(inputSchema = klankeInput, path = "/rest/other")))
            .containsExactly("POST /rest/saker: missing in klanke-mock")
    }

    @Test
    fun `mock must accept every request Klanke accepts`() {
        val mockInput =
            """
            {
              "type": "object",
              "properties": {
                "fnr": { "type": "string" },
                "frist": { "type": "string", "format": "date" },
                "sakstyper": { "type": "array", "items": { "type": "string", "enum": ["KLAGE"] } }
              },
              "required": ["fnr", "frist", "sakstyper"]
            }
            """.trimIndent()

        assertThat(KlankeContract.mismatches(klanke = spec(klankeInput), mock = spec(mockInput))).containsExactlyInAnyOrder(
            "POST /rest/saker request.frist: required in klanke-mock, not in Klanke",
            "POST /rest/saker request.frist: null is accepted by Klanke, not by klanke-mock",
            "POST /rest/saker request.sakstyper[]: klanke-mock does not accept [ANKE]",
        )
    }

    @Test
    fun `mock must only return what Klanke can return`() {
        val mock = spec(inputSchema = klankeInput, outputSchema = """{ "type": ["string", "null"], "enum": ["A", "C"] }""")

        assertThat(KlankeContract.mismatches(klanke = spec(klankeInput), mock = mock)).containsExactlyInAnyOrder(
            "POST /rest/saker response: klanke-mock can return null, Klanke cannot",
            "POST /rest/saker response: klanke-mock can return [C], Klanke cannot",
        )
    }

    @Test
    fun `finds properties with another type or format`() {
        val mockInput =
            klankeInput
                .replace(
                    oldValue = """"format": "date"""",
                    newValue = """"format": "date-time"""",
                ).replace(oldValue = """"fnr": { "type": "string" }""", newValue = """"fnr": { "type": "integer" }""")

        assertThat(KlankeContract.mismatches(klanke = spec(klankeInput), mock = spec(mockInput))).containsExactlyInAnyOrder(
            "POST /rest/saker request.fnr: type [integer] in klanke-mock, [string] in Klanke",
            "POST /rest/saker request.frist: format date-time in klanke-mock, date in Klanke",
        )
    }
}
