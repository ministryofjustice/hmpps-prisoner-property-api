package uk.gov.justice.digital.hmpps.prisonerpropertyapi.client

import org.springframework.beans.factory.annotation.Qualifier
import org.springframework.stereotype.Component
import org.springframework.web.reactive.function.client.WebClient
import org.springframework.web.reactive.function.client.bodyToMono
import java.time.LocalDateTime

/**
 * Calls person-location-api for the prisons a person has stayed at, used to build the "admitted / transferred
 * in" timeline items at read time. Needs ROLE_PERSON_LOCATION__PERIOD_OF_CUSTODY__RO on the system client.
 */
@Component
class PersonLocationClient(
  @param:Qualifier("personLocationWebClient") private val personLocationWebClient: WebClient,
) {

  /**
   * Every period of custody for the person, each with its prison stays, oldest first. An unknown person has no
   * periods rather than a 404. Errors are passed on: the caller decides what to do without the timeline.
   */
  fun getTimeline(prisonerNumber: String): PersonTimeline? = personLocationWebClient
    .get()
    .uri("/integrations/people/{prisonerNumber}/timeline", prisonerNumber)
    .retrieve()
    .bodyToMono<PersonTimeline>()
    .block()
}

/** The subset of person-location-api's Timeline we consume. Unmapped fields are ignored. */
data class PersonTimeline(
  val periods: List<CustodyPeriod>,
)

/**
 * One unbroken period of custody. A return from court or temporary absence to the same prison does not start a
 * new stay, so the first stay is the admission and every later one is a transfer in.
 */
data class CustodyPeriod(
  val stays: List<PrisonStay>,
)

data class PrisonStay(
  val prison: StayPrison,
  val arrival: StayArrival,
)

data class StayPrison(val code: String)

data class StayArrival(val at: LocalDateTime)
