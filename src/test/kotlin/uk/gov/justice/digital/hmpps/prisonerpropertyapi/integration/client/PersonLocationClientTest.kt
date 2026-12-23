package uk.gov.justice.digital.hmpps.prisonerpropertyapi.integration.client

import org.assertj.core.api.Assertions.assertThat
import org.junit.jupiter.api.BeforeEach
import org.junit.jupiter.api.Test
import org.springframework.beans.factory.annotation.Autowired
import uk.gov.justice.digital.hmpps.prisonerpropertyapi.client.PersonLocationClient
import uk.gov.justice.digital.hmpps.prisonerpropertyapi.integration.IntegrationTestBase
import uk.gov.justice.digital.hmpps.prisonerpropertyapi.integration.wiremock.HmppsAuthApiExtension.Companion.hmppsAuth
import uk.gov.justice.digital.hmpps.prisonerpropertyapi.integration.wiremock.PersonLocationApiExtension.Companion.personLocation
import java.time.LocalDateTime

class PersonLocationClientTest : IntegrationTestBase() {

  @Autowired
  private lateinit var personLocationClient: PersonLocationClient

  @BeforeEach
  fun stubToken() {
    hmppsAuth.stubGrantToken()
  }

  @Test
  fun `returns each period of custody with its prison stays`() {
    personLocation.stubGetTimeline(
      "A1234BC",
      listOf("LEI" to "2026-01-01T09:00:00"),
      listOf("LEI" to "2026-02-01T09:00:00", "MDI" to "2026-03-01T10:15:30"),
    )

    val periods = personLocationClient.getTimeline("A1234BC")!!.periods

    assertThat(periods.map { period -> period.stays.map { it.prison.code } })
      .containsExactly(listOf("LEI"), listOf("LEI", "MDI"))
    assertThat(periods.last().stays.last().arrival.at).isEqualTo(LocalDateTime.parse("2026-03-01T10:15:30"))
  }

  @Test
  fun `returns no periods for a person who is not known`() {
    personLocation.stubGetTimeline("A0000AA")

    assertThat(personLocationClient.getTimeline("A0000AA")!!.periods).isEmpty()
  }
}
