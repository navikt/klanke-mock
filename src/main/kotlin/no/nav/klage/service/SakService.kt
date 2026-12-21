package no.nav.klage.service

import no.nav.klage.domain.AssignedInKabalInput
import no.nav.klage.domain.CreateSakInput
import no.nav.klage.domain.FeilregistrertInKabalInput
import no.nav.klage.domain.GetSakAppAccessInput
import no.nav.klage.domain.HandledInKabalInput
import no.nav.klage.domain.KlankeSearchInput
import no.nav.klage.domain.Mottaker
import no.nav.klage.domain.Nivaa
import no.nav.klage.domain.Sak
import no.nav.klage.domain.SakDefaults
import no.nav.klage.domain.SakFinishedInput
import no.nav.klage.domain.SakFromKlanke
import no.nav.klage.domain.SakStatus
import no.nav.klage.domain.Sakstype
import no.nav.klage.domain.Status
import no.nav.klage.domain.TypeResultat
import no.nav.klage.domain.UpdateSakInput
import no.nav.klage.domain.Utfall
import no.nav.klage.getLogger
import no.nav.klage.repository.SakRepository
import org.springframework.http.HttpStatus
import org.springframework.stereotype.Service
import org.springframework.transaction.annotation.Transactional
import org.springframework.web.server.ResponseStatusException
import java.security.SecureRandom
import java.time.LocalDate
import java.time.format.DateTimeFormatter
import java.time.format.DateTimeParseException

@Service
@Transactional
class SakService(
    private val sakRepository: SakRepository,
) {
    companion object {
        @Suppress("JAVA_CLASS_ON_COMPANION")
        private val logger = getLogger(javaClass.enclosingClass)

        const val SAK_ID_LENGTH = 10
        const val SAK_ID_MAX_ATTEMPTS = 5
        private const val SAK_ID_ALPHABET = "abcdefghijklmnopqrstuvwxyz0123456789"
        private val secureRandom = SecureRandom()
    }

    fun searchSaker(klankeSearchInput: KlankeSearchInput): List<SakFromKlanke> {
        val sakstyper = klankeSearchInput.resolveSakstyper()
        val findAll = sakRepository.findAll()
        logger.debug("searchSaker.input: {}", klankeSearchInput)
        logger.debug("searchSaker: findAll: {}", findAll)
        return findAll
            .filter {
                it.fnr == klankeSearchInput.fnr &&
                    it.status in listOf(SakStatus.ST, SakStatus.IP) &&
                    it.sakstype in sakstyper
            }.sortedByDescending { it.vedtaksdatoAsString }
            .mapNotNull { sak ->
                // Like the real Klanke, which leaves out saker it cannot map instead of failing the whole search
                val vedtaksdato = sak.toVedtaksdatoOrNull()
                if (vedtaksdato == null) {
                    logger.warn("Leaving out sak {} from search, invalid vedtaksdato", sak.id)
                    null
                } else {
                    sak.toSakFromKlanke(vedtaksdato = vedtaksdato)
                }
            }.also {
                logger.debug("searchSaker: {}", it)
            }
    }

    fun setHandledInKabal(
        sakId: String,
        handledInKabalInput: HandledInKabalInput,
    ) {
        val svardato = handledInKabalInput.resolveFristAsString()
        findSakOrNotFound(sakId).apply {
            status = SakStatus.IP
            saksbehandlerIdent = "KABAL"
            svardatoAsString = svardato
        }
    }

    fun setAssignedInKabal(
        sakId: String,
        assignedInKabalInput: AssignedInKabalInput,
    ) {
        findSakOrNotFound(sakId).apply {
            status = SakStatus.UB
            saksbehandlerIdent = assignedInKabalInput.saksbehandlerIdent
            if (assignedInKabalInput.enhetsnummer != null) {
                enhetsnummer = assignedInKabalInput.enhetsnummer
            }
        }
    }

    fun setSakFinished(
        sakId: String,
        sakFinishedInput: SakFinishedInput,
    ) {
        findSakOrNotFound(sakId).apply {
            status = SakStatus.FINISHED
            utfall = sakFinishedInput.utfall
            saksbehandlerIdent = sakFinishedInput.saksbehandlerIdent
        }
    }

    fun setSakFeilregistrert(
        sakId: String,
        feilregistrertInKabalInput: FeilregistrertInKabalInput,
    ) {
        findSakOrNotFound(sakId).apply {
            status = SakStatus.ST
            saksbehandlerIdent = feilregistrertInKabalInput.saksbehandlerIdent
        }
    }

    fun getSakAppAccess(
        sakId: String,
        input: GetSakAppAccessInput,
    ): SakFromKlanke {
        val sak =
            sakRepository.findById(sakId).orElseThrow {
                ResponseStatusException(HttpStatus.NOT_FOUND, "Sak $sakId ble ikke funnet")
            }
        val vedtaksdato =
            sak.toVedtaksdatoOrNull()
                ?: throw ResponseStatusException(HttpStatus.CONFLICT, "Sak $sakId mangler gyldig vedtaksdato (yyyyMMdd)")
        return sak.toSakFromKlanke(vedtaksdato = vedtaksdato)
    }

    private fun findSakOrNotFound(sakId: String): Sak =
        sakRepository.findById(sakId).orElseThrow {
            ResponseStatusException(HttpStatus.NOT_FOUND, "Sak $sakId ble ikke funnet")
        }

    private fun KlankeSearchInput.resolveSakstyper(): List<Sakstype> =
        when {
            sakstype != null && sakstyper != null -> throw badRequest("Send enten sakstype eller sakstyper, ikke begge")
            sakstyper != null -> sakstyper.distinct().ifEmpty { throw badRequest("sakstyper kan ikke være tom") }
            sakstype != null -> listOf(sakstype)
            else -> throw badRequest("sakstyper mangler")
        }

    private fun HandledInKabalInput.resolveFristAsString(): String =
        when {
            frist != null && fristAsString != null -> throw badRequest("Send enten frist eller fristAsString, ikke begge")
            frist != null -> frist.format(DateTimeFormatter.BASIC_ISO_DATE)
            fristAsString != null -> fristAsString
            else -> throw badRequest("frist mangler")
        }

    private fun badRequest(reason: String) = ResponseStatusException(HttpStatus.BAD_REQUEST, reason)

    private fun Sak.toVedtaksdatoOrNull(): LocalDate? =
        try {
            LocalDate.parse(vedtaksdatoAsString, DateTimeFormatter.BASIC_ISO_DATE)
        } catch (_: DateTimeParseException) {
            null
        }

    private fun Sak.toSakFromKlanke(vedtaksdato: LocalDate): SakFromKlanke =
        SakFromKlanke(
            sakId = id,
            fagsakId = fagsakId,
            tema = tema,
            utfall = utfall,
            enhetsnummer = enhetsnummer,
            vedtaksdato = vedtaksdato,
            fnr = fnr,
            sakstype = sakstype,
            typeResultat = typeResultat,
            nivaa = nivaa,
        )

    fun getAllSaker(): List<Sak> = sakRepository.findAll().sortedBy { it.id }

    fun getEnums(): Map<String, List<String>> =
        mapOf(
            "utfall" to Utfall.entries.map { it.name },
            "sakstype" to Sakstype.entries.map { it.name },
            "status" to SakStatus.entries.map { it.name },
            "typeResultat" to TypeResultat.entries.map { it.name },
            "nivaa" to Nivaa.entries.map { it.name },
        )

    fun createSak(input: CreateSakInput): Sak =
        sakRepository.save(
            Sak(
                id = generateSakId(),
                fagsakId = input.fagsakId,
                tema = input.tema ?: SakDefaults.TEMA,
                utfall = input.utfall ?: SakDefaults.UTFALL,
                enhetsnummer = input.enhetsnummer ?: SakDefaults.ENHETSNUMMER,
                vedtaksdatoAsString = input.vedtaksdatoAsString ?: SakDefaults.VEDTAKSDATO_AS_STRING,
                svardatoAsString = input.svardatoAsString ?: SakDefaults.SVARDATO_AS_STRING,
                fnr = input.fnr,
                sakstype = input.sakstype ?: SakDefaults.SAKSTYPE,
                status = input.status ?: SakDefaults.STATUS,
                saksbehandlerIdent = input.saksbehandlerIdent ?: SakDefaults.SAKSBEHANDLER_IDENT,
                typeResultat = input.typeResultat ?: SakDefaults.TYPE_RESULTAT,
                nivaa = input.nivaa ?: SakDefaults.NIVAA,
            ),
        )

    fun getDefaults(): Map<String, String> = SakDefaults.asMap()

    /**
     * Generates a new sak id: [SAK_ID_LENGTH] random characters from `[a-z0-9]`.
     *
     * Shorter than a UUID so it is easy to read and type in tests and the UI, while 36^10
     * (about 3.7e15) possible values make collisions very unlikely. Random rather than sequential,
     * so it does not depend on the format of existing (hand picked) ids. JPA `save` would overwrite
     * an existing row with the same id, so a taken id is retried, but only a few times.
     */
    private fun generateSakId(): String {
        repeat(SAK_ID_MAX_ATTEMPTS) {
            val id =
                (1..SAK_ID_LENGTH)
                    .map { SAK_ID_ALPHABET[secureRandom.nextInt(SAK_ID_ALPHABET.length)] }
                    .joinToString("")
            if (!sakRepository.existsById(id)) {
                return id
            }
            logger.warn("Generated sak id {} already exists, retrying", id)
        }
        error("Could not generate a unique sak id after $SAK_ID_MAX_ATTEMPTS attempts")
    }

    fun updateSak(
        sakId: String,
        input: UpdateSakInput,
    ): Sak {
        if (input.id != null && input.id != sakId) {
            throw ResponseStatusException(
                HttpStatus.BAD_REQUEST,
                "Sak id ${input.id} in body does not match sakId $sakId in path. The id of a sak cannot be changed",
            )
        }
        if (!sakRepository.existsById(sakId)) {
            throw ResponseStatusException(HttpStatus.NOT_FOUND, "Sak with id $sakId not found")
        }
        return sakRepository.save(
            Sak(
                id = sakId,
                fagsakId = input.fagsakId,
                tema = input.tema,
                utfall = input.utfall,
                enhetsnummer = input.enhetsnummer,
                vedtaksdatoAsString = input.vedtaksdatoAsString,
                svardatoAsString = input.svardatoAsString,
                fnr = input.fnr,
                sakstype = input.sakstype,
                status = input.status,
                saksbehandlerIdent = input.saksbehandlerIdent,
                typeResultat = input.typeResultat,
                nivaa = input.nivaa,
            ),
        )
    }

    fun deleteSak(sakId: String) {
        if (!sakRepository.existsById(sakId)) {
            throw ResponseStatusException(HttpStatus.NOT_FOUND, "Sak with id $sakId not found")
        }
        sakRepository.deleteById(sakId)
    }
}
