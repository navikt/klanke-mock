package no.nav.klage.service

import io.mockk.every
import io.mockk.just
import io.mockk.mockk
import io.mockk.runs
import io.mockk.slot
import io.mockk.verify
import no.nav.klage.domain.AssignedInKabalInput
import no.nav.klage.domain.CreateSakInput
import no.nav.klage.domain.GetSakAppAccessInput
import no.nav.klage.domain.HandledInKabalInput
import no.nav.klage.domain.KlankeSearchInput
import no.nav.klage.domain.Nivaa
import no.nav.klage.domain.Sak
import no.nav.klage.domain.SakDefaults
import no.nav.klage.domain.SakStatus
import no.nav.klage.domain.Sakstype
import no.nav.klage.domain.TypeResultat
import no.nav.klage.domain.UpdateSakInput
import no.nav.klage.domain.Utfall
import no.nav.klage.repository.SakRepository
import org.assertj.core.api.Assertions.assertThat
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.assertThrows
import org.springframework.http.HttpStatus
import org.springframework.web.server.ResponseStatusException
import java.time.LocalDate
import java.util.Optional

class SakServiceTest {
    private val sakRepository: SakRepository = mockk()
    private val sakService = SakService(sakRepository = sakRepository)

    @Test
    fun `getAllSaker returns all saker sorted by id`() {
        val sakB = createSak(id = "b")
        val sakA = createSak(id = "a")
        val sakC = createSak(id = "c")
        every { sakRepository.findAll() } returns listOf(sakB, sakC, sakA)

        val result = sakService.getAllSaker()

        assertThat(result.map { it.id }).containsExactly("a", "b", "c")
    }

    @Test
    fun `getAllSaker returns empty list when there are no saker`() {
        every { sakRepository.findAll() } returns emptyList()

        assertThat(sakService.getAllSaker()).isEmpty()
    }

    @Test
    fun `getEnums returns all enum values keyed by Sak field name`() {
        val result = sakService.getEnums()

        assertThat(result).containsOnlyKeys("utfall", "sakstype", "status", "typeResultat", "nivaa")
        assertThat(result["utfall"]).isEqualTo(Utfall.entries.map { it.name })
        assertThat(result["sakstype"]).isEqualTo(Sakstype.entries.map { it.name })
        assertThat(result["status"]).isEqualTo(SakStatus.entries.map { it.name })
        assertThat(result["typeResultat"]).isEqualTo(TypeResultat.entries.map { it.name })
        assertThat(result["nivaa"]).isEqualTo(Nivaa.entries.map { it.name })
    }

    @Test
    fun `createSak saves sak with generated id and fields from input`() {
        val saved = slot<Sak>()
        every { sakRepository.existsById(any()) } returns false
        every { sakRepository.save(capture(saved)) } answers { firstArg() }

        val result = sakService.createSak(createSakInput())

        assertThat(result).isSameAs(saved.captured)
        assertThat(result.id).matches("^[a-z0-9]{10}$")
        assertThat(result)
            .usingRecursiveComparison()
            .ignoringFields("id")
            .isEqualTo(createSak(id = result.id))
        verify(exactly = 1) { sakRepository.existsById(result.id) }
    }

    @Test
    fun `createSak applies defaults for fields not set in input`() {
        every { sakRepository.existsById(any()) } returns false
        every { sakRepository.save(any()) } answers { firstArg() }

        val result = sakService.createSak(CreateSakInput(fagsakId = "fagsak1", fnr = "12345678910"))

        assertThat(result)
            .usingRecursiveComparison()
            .ignoringFields("id")
            .isEqualTo(
                Sak(
                    id = result.id,
                    fagsakId = "fagsak1",
                    tema = "SYK",
                    utfall = Utfall.AVSLAG,
                    enhetsnummer = "4291",
                    vedtaksdatoAsString = "",
                    svardatoAsString = "",
                    fnr = "12345678910",
                    sakstype = Sakstype.KLAGE,
                    status = SakStatus.ST,
                    saksbehandlerIdent = "SYSTEMBRUKER",
                    typeResultat = TypeResultat.INNSTILLING_1,
                    nivaa = Nivaa.TK,
                ),
            )
    }

    @Test
    fun `getDefaults returns defaults keyed by Sak field name`() {
        assertThat(sakService.getDefaults()).containsExactlyEntriesOf(SakDefaults.asMap())
        assertThat(sakService.getDefaults().keys).allSatisfy { field ->
            assertThat(Sak::class.java.getDeclaredField(field)).isNotNull()
        }
    }

    @Test
    fun `createSak generates different ids`() {
        every { sakRepository.existsById(any()) } returns false
        every { sakRepository.save(any()) } answers { firstArg() }

        val ids = (1..20).map { sakService.createSak(createSakInput()).id }

        assertThat(ids).allMatch { it.matches(Regex("^[a-z0-9]{10}$")) }
        assertThat(ids).doesNotHaveDuplicates()
    }

    @Test
    fun `createSak retries when generated id already exists`() {
        val checkedIds = mutableListOf<String>()
        every { sakRepository.existsById(capture(checkedIds)) } returnsMany listOf(true, false)
        every { sakRepository.save(any()) } answers { firstArg() }

        val result = sakService.createSak(createSakInput())

        assertThat(checkedIds).hasSize(2)
        assertThat(checkedIds[0]).isNotEqualTo(checkedIds[1])
        assertThat(result.id).isEqualTo(checkedIds[1])
        verify(exactly = 1) { sakRepository.save(any()) }
    }

    @Test
    fun `createSak gives up after max attempts when every generated id exists`() {
        every { sakRepository.existsById(any()) } returns true

        assertThrows<IllegalStateException> { sakService.createSak(createSakInput()) }

        verify(exactly = SakService.SAK_ID_MAX_ATTEMPTS) { sakRepository.existsById(any()) }
        verify(exactly = 0) { sakRepository.save(any()) }
    }

    @Test
    fun `deleteSak deletes existing sak`() {
        every { sakRepository.existsById("sak1") } returns true
        every { sakRepository.deleteById("sak1") } just runs

        sakService.deleteSak(sakId = "sak1")

        verify(exactly = 1) { sakRepository.deleteById("sak1") }
    }

    @Test
    fun `deleteSak throws not found when sak does not exist`() {
        every { sakRepository.existsById("missing") } returns false

        val exception = assertThrows<ResponseStatusException> { sakService.deleteSak(sakId = "missing") }

        assertThat(exception.statusCode).isEqualTo(HttpStatus.NOT_FOUND)
        verify(exactly = 0) { sakRepository.deleteById(any()) }
    }

    @Test
    fun `updateSak saves sak with id from path and fields from input`() {
        val saved = slot<Sak>()
        every { sakRepository.existsById("sak1") } returns true
        every { sakRepository.save(capture(saved)) } answers { firstArg() }

        val result = sakService.updateSak(sakId = "sak1", input = updateSakInput(id = null))

        assertThat(result).isSameAs(saved.captured)
        assertThat(result.id).isEqualTo("sak1")
        assertThat(result).usingRecursiveComparison().isEqualTo(createSak(id = "sak1"))
    }

    @Test
    fun `updateSak accepts id in body matching path`() {
        every { sakRepository.existsById("sak1") } returns true
        every { sakRepository.save(any()) } answers { firstArg() }

        val result = sakService.updateSak(sakId = "sak1", input = updateSakInput(id = "sak1"))

        assertThat(result.id).isEqualTo("sak1")
    }

    @Test
    fun `updateSak throws not found when sak does not exist`() {
        every { sakRepository.existsById("missing") } returns false

        val exception =
            assertThrows<ResponseStatusException> {
                sakService.updateSak(sakId = "missing", input = updateSakInput(id = null))
            }

        assertThat(exception.statusCode).isEqualTo(HttpStatus.NOT_FOUND)
        verify(exactly = 0) { sakRepository.save(any()) }
    }

    @Test
    fun `updateSak throws bad request when id in body does not match path`() {
        val exception =
            assertThrows<ResponseStatusException> {
                sakService.updateSak(sakId = "sak1", input = updateSakInput(id = "other"))
            }

        assertThat(exception.statusCode).isEqualTo(HttpStatus.BAD_REQUEST)
        verify(exactly = 0) { sakRepository.save(any()) }
    }

    @Test
    fun `searchSaker maps vedtaksdato to LocalDate and leaves out saker with invalid vedtaksdato`() {
        val valid = createSak(id = "valid", vedtaksdatoAsString = "20260101")
        val invalid = createSak(id = "invalid", vedtaksdatoAsString = "")
        every { sakRepository.findAll() } returns listOf(valid, invalid)

        val result = sakService.searchSaker(KlankeSearchInput(fnr = valid.fnr, sakstype = valid.sakstype))

        assertThat(result.map { it.sakId }).containsExactly("valid")
        assertThat(result.single().vedtaksdato).isEqualTo(LocalDate.of(2026, 1, 1))
    }

    @Test
    fun `searchSaker with sakstyper returns saker of all given sakstyper`() {
        val klage = createSak(id = "klage", vedtaksdatoAsString = "20260101", sakstype = Sakstype.KLAGE)
        val anke = createSak(id = "anke", vedtaksdatoAsString = "20260101", sakstype = Sakstype.ANKE)
        val tilbakebetaling = createSak(id = "tilbakebetaling", vedtaksdatoAsString = "20260101", sakstype = Sakstype.KLAGE_TILBAKEBETALING)
        every { sakRepository.findAll() } returns listOf(klage, anke, tilbakebetaling)

        val result =
            sakService.searchSaker(KlankeSearchInput(fnr = klage.fnr, sakstyper = listOf(Sakstype.KLAGE, Sakstype.ANKE)))

        assertThat(result.map { it.sakId }).containsExactlyInAnyOrder("klage", "anke")
    }

    @Test
    fun `searchSaker throws bad request without sakstype, with empty sakstyper or with both`() {
        listOf(
            KlankeSearchInput(fnr = "12345678910"),
            KlankeSearchInput(fnr = "12345678910", sakstyper = emptyList()),
            KlankeSearchInput(fnr = "12345678910", sakstype = Sakstype.ANKE, sakstyper = listOf(Sakstype.ANKE)),
        ).forEach { input ->
            val exception = assertThrows<ResponseStatusException> { sakService.searchSaker(input) }

            assertThat(exception.statusCode).isEqualTo(HttpStatus.BAD_REQUEST)
        }
    }

    @Test
    fun `getSakAppAccess maps sak`() {
        every { sakRepository.findById("sak1") } returns Optional.of(createSak(id = "sak1", vedtaksdatoAsString = "20260101"))

        val result = sakService.getSakAppAccess(sakId = "sak1", input = GetSakAppAccessInput(saksbehandlerIdent = "Z123456"))

        assertThat(result.sakId).isEqualTo("sak1")
        assertThat(result.vedtaksdato).isEqualTo(LocalDate.of(2026, 1, 1))
    }

    @Test
    fun `getSakAppAccess throws not found when sak does not exist, like the real Klanke`() {
        every { sakRepository.findById("missing") } returns Optional.empty()

        val exception =
            assertThrows<ResponseStatusException> {
                sakService.getSakAppAccess(sakId = "missing", input = GetSakAppAccessInput(saksbehandlerIdent = "Z123456"))
            }

        assertThat(exception.statusCode).isEqualTo(HttpStatus.NOT_FOUND)
    }

    @Test
    fun `getSakAppAccess throws conflict when vedtaksdato is invalid`() {
        every { sakRepository.findById("sak1") } returns Optional.of(createSak(id = "sak1", vedtaksdatoAsString = ""))

        val exception =
            assertThrows<ResponseStatusException> {
                sakService.getSakAppAccess(sakId = "sak1", input = GetSakAppAccessInput(saksbehandlerIdent = "Z123456"))
            }

        assertThat(exception.statusCode).isEqualTo(HttpStatus.CONFLICT)
    }

    @Test
    fun `setHandledInKabal stores frist as svardato`() {
        val sak = createSak(id = "sak1")
        every { sakRepository.findById("sak1") } returns Optional.of(sak)

        sakService.setHandledInKabal(sakId = "sak1", handledInKabalInput = HandledInKabalInput(fristAsString = "20260201"))

        assertThat(sak.svardatoAsString).isEqualTo("20260201")
        assertThat(sak.status).isEqualTo(SakStatus.IP)
    }

    @Test
    fun `setHandledInKabal stores frist as LocalDate in the same format as fristAsString`() {
        val sak = createSak(id = "sak1")
        every { sakRepository.findById("sak1") } returns Optional.of(sak)

        sakService.setHandledInKabal(sakId = "sak1", handledInKabalInput = HandledInKabalInput(frist = LocalDate.of(2026, 2, 1)))

        assertThat(sak.svardatoAsString).isEqualTo("20260201")
    }

    @Test
    fun `setHandledInKabal throws bad request without frist or with both frist and fristAsString`() {
        listOf(
            HandledInKabalInput(),
            HandledInKabalInput(frist = LocalDate.of(2026, 2, 1), fristAsString = "20260201"),
        ).forEach { input ->
            val exception =
                assertThrows<ResponseStatusException> { sakService.setHandledInKabal(sakId = "sak1", handledInKabalInput = input) }

            assertThat(exception.statusCode).isEqualTo(HttpStatus.BAD_REQUEST)
        }
    }

    @Test
    fun `updates throw not found when sak does not exist, like the real Klanke`() {
        every { sakRepository.findById("missing") } returns Optional.empty()

        val exception =
            assertThrows<ResponseStatusException> {
                sakService.setAssignedInKabal(
                    sakId = "missing",
                    assignedInKabalInput = AssignedInKabalInput(saksbehandlerIdent = "Z123456", enhetsnummer = null),
                )
            }

        assertThat(exception.statusCode).isEqualTo(HttpStatus.NOT_FOUND)
    }

    private fun createSak(
        id: String,
        vedtaksdatoAsString: String = "2026-01-01",
        sakstype: Sakstype = Sakstype.KLAGE,
    ): Sak =
        Sak(
            id = id,
            fagsakId = "fagsak1",
            tema = "AAP",
            utfall = Utfall.AVSLAG,
            enhetsnummer = "4219",
            vedtaksdatoAsString = vedtaksdatoAsString,
            svardatoAsString = "2026-01-15",
            fnr = "12345678910",
            sakstype = sakstype,
            status = SakStatus.ST,
            saksbehandlerIdent = "Z123456",
            typeResultat = TypeResultat.RESULTAT,
            nivaa = Nivaa.KA,
        )

    private fun createSakInput(): CreateSakInput =
        CreateSakInput(
            fagsakId = "fagsak1",
            tema = "AAP",
            utfall = Utfall.AVSLAG,
            enhetsnummer = "4219",
            vedtaksdatoAsString = "2026-01-01",
            svardatoAsString = "2026-01-15",
            fnr = "12345678910",
            sakstype = Sakstype.KLAGE,
            status = SakStatus.ST,
            saksbehandlerIdent = "Z123456",
            typeResultat = TypeResultat.RESULTAT,
            nivaa = Nivaa.KA,
        )

    private fun updateSakInput(id: String?): UpdateSakInput =
        UpdateSakInput(
            id = id,
            fagsakId = "fagsak1",
            tema = "AAP",
            utfall = Utfall.AVSLAG,
            enhetsnummer = "4219",
            vedtaksdatoAsString = "2026-01-01",
            svardatoAsString = "2026-01-15",
            fnr = "12345678910",
            sakstype = Sakstype.KLAGE,
            status = SakStatus.ST,
            saksbehandlerIdent = "Z123456",
            typeResultat = TypeResultat.RESULTAT,
            nivaa = Nivaa.KA,
        )
}
