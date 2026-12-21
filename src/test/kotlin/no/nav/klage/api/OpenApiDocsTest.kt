package no.nav.klage.api

import io.mockk.mockk
import no.nav.klage.config.OpenApiConfig
import no.nav.klage.repository.SakRepository
import org.assertj.core.api.Assertions.assertThat
import org.junit.jupiter.api.Test
import org.springframework.beans.factory.annotation.Value
import org.springframework.boot.test.context.SpringBootTest
import org.springframework.boot.test.context.TestConfiguration
import org.springframework.context.annotation.Bean
import tools.jackson.databind.json.JsonMapper
import java.net.URI
import java.net.http.HttpClient
import java.net.http.HttpRequest
import java.net.http.HttpResponse

// Starts the web layer without a database, so it runs without Docker.
@SpringBootTest(
    webEnvironment = SpringBootTest.WebEnvironment.RANDOM_PORT,
    properties = [
        "spring.autoconfigure.exclude=" +
            "org.springframework.boot.jdbc.autoconfigure.DataSourceAutoConfiguration," +
            "org.springframework.boot.flyway.autoconfigure.FlywayAutoConfiguration," +
            "org.springframework.boot.hibernate.autoconfigure.HibernateJpaAutoConfiguration," +
            "org.springframework.boot.data.jpa.autoconfigure.DataJpaRepositoriesAutoConfiguration",
    ],
)
class OpenApiDocsTest(
    @Value("\${local.server.port}") private val port: Int,
) {
    @TestConfiguration
    class MockRepositoryConfig {
        @Bean
        fun sakRepository(): SakRepository = mockk()
    }

    private val client = HttpClient.newBuilder().followRedirects(HttpClient.Redirect.NORMAL).build()

    private fun get(path: String): HttpResponse<String> =
        client.send(
            HttpRequest.newBuilder(URI.create("http://localhost:$port$path")).build(),
            HttpResponse.BodyHandlers.ofString(),
        )

    @Test
    fun `api docs are served as json and include the saker endpoints`() {
        val response = get("/v3/api-docs")

        assertThat(response.statusCode()).isEqualTo(200)
        assertThat(response.headers().firstValue("Content-Type")).hasValueSatisfying {
            assertThat(it).startsWith("application/json")
        }
        assertThat(response.body()).contains("\"/mock-data/saker\"", "\"/mock-data/saker/{sakId}\"", "\"title\":\"klanke-mock\"")
        assertThat(response.body()).doesNotContain("\"/\":")
    }

    @Test
    fun `api docs group endpoints by controller tag`() {
        val docs = JsonMapper.builder().build().readTree(get("/v3/api-docs").body())

        val tagNames: List<String> = docs.path("tags").values().map { it.path("name").asString() }
        assertThat(tagNames).containsExactly(OpenApiConfig.KLANKE_API_TAG, OpenApiConfig.MOCK_DATA_TAG)

        val operationsByTag =
            docs
                .path("paths")
                .properties()
                .flatMap { (path, operations) ->
                    operations.properties().map { (method, operation) ->
                        operation
                            .path("tags")
                            .values()
                            .single()
                            .asString() to "${method.uppercase()} $path"
                    }
                }.groupBy(keySelector = { it.first }, valueTransform = { it.second })

        assertThat(operationsByTag.keys).containsExactlyInAnyOrder(OpenApiConfig.KLANKE_API_TAG, OpenApiConfig.MOCK_DATA_TAG)
        assertThat(operationsByTag[OpenApiConfig.KLANKE_API_TAG]).containsExactlyInAnyOrder(
            "POST /rest/saker",
            "POST /rest/saker/{sakId}",
            "POST /rest/saker/{sakId}/handledinkabal",
            "POST /rest/saker/{sakId}/assignedinkabal",
            "POST /rest/saker/{sakId}/finished",
            "POST /rest/saker/{sakId}/feilregistrertinkabal",
        )
        assertThat(operationsByTag[OpenApiConfig.MOCK_DATA_TAG]).containsExactlyInAnyOrder(
            "GET /mock-data/saker",
            "POST /mock-data/saker",
            "PUT /mock-data/saker/{sakId}",
            "DELETE /mock-data/saker/{sakId}",
            "GET /mock-data/enums",
            "GET /mock-data/defaults",
        )
    }

    // klanke-openapi.json is a copy of klanke/openapi/klanke-rest.json. Copy it again when the API of Klanke changes.
    @Test
    fun `mirrors the REST API of the real Klanke`() {
        val jsonMapper = JsonMapper.builder().build()
        val klanke = jsonMapper.readTree(javaClass.getResourceAsStream("/klanke-openapi.json"))
        val mock = jsonMapper.readTree(get("/v3/api-docs").body())

        assertThat(KlankeContract.mismatches(klanke = klanke, mock = mock)).isEmpty()
    }

    @Test
    fun `swagger ui and its assets are served`() {
        val ui = get("/swagger-ui.html")
        assertThat(ui.statusCode()).isEqualTo(200)
        assertThat(ui.uri().path).isEqualTo("/swagger-ui/index.html")

        assertThat(get("/swagger-ui/swagger-ui.css").statusCode()).isEqualTo(200)
    }
}
