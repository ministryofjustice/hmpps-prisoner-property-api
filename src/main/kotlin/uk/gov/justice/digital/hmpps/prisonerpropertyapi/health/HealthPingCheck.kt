@file:Suppress("ktlint:standard:filename")

package uk.gov.justice.digital.hmpps.prisonerpropertyapi.health

import org.springframework.beans.factory.annotation.Qualifier
import org.springframework.stereotype.Component
import org.springframework.web.reactive.function.client.WebClient
import uk.gov.justice.hmpps.kotlin.health.HealthPingCheck

// HMPPS Auth health ping is required if your service calls HMPPS Auth to get a token to call other services
@Component("hmppsAuth")
class HmppsAuthHealthPing(@Qualifier("hmppsAuthHealthWebClient") webClient: WebClient) : HealthPingCheck(webClient)

@Component("prisonerSearchApi")
class PrisonerSearchApiHealthPing(@Qualifier("prisonerSearchHealthWebClient") webClient: WebClient) : HealthPingCheck(webClient)

@Component("prisonRegisterApi")
class PrisonRegisterApiHealthPing(@Qualifier("prisonRegisterWebClient") webClient: WebClient) : HealthPingCheck(webClient)

@Component("locationsInsidePrisonApi")
class LocationsInsidePrisonApiHealthPing(@Qualifier("locationsHealthWebClient") webClient: WebClient) : HealthPingCheck(webClient)

@Component("personLocationApi")
class PersonLocationApiHealthPing(@Qualifier("personLocationHealthWebClient") webClient: WebClient) : HealthPingCheck(webClient)
