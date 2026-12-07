package uk.gov.justice.digital.hmpps.prisonerpropertyapi.service

import org.assertj.core.api.Assertions.assertThat
import org.junit.jupiter.api.Test
import org.mockito.kotlin.mock
import org.mockito.kotlin.whenever
import uk.gov.justice.digital.hmpps.prisonerpropertyapi.client.PrisonDto
import uk.gov.justice.digital.hmpps.prisonerpropertyapi.client.PrisonRegisterClient

class PrisonRegisterServiceTest {
  private val prisonRegisterClient: PrisonRegisterClient = mock()
  private val service = PrisonRegisterService(prisonRegisterClient)

  @Test
  fun `getActivePrisons returns the list of active prisons from prison-register`() {
    whenever(prisonRegisterClient.getActivePrisons()).thenReturn(
      listOf(
        PrisonDto("MDI", "Moorland (HMP & YOI)", true),
        PrisonDto("LEI", "Leeds (HMP)", true),
        PrisonDto("WWI", "Wandsworth (HMP)", true),
      ),
    )

    val result = service.getActivePrisons()

    assertThat(result).hasSize(3)
    assertThat(result.map { it.prisonId }).containsExactly("MDI", "LEI", "WWI")
    assertThat(result.map { it.prisonName }).containsExactly("Moorland (HMP & YOI)", "Leeds (HMP)", "Wandsworth (HMP)")
    assertThat(result).allMatch { it.active }
  }

  @Test
  fun `getActivePrisons returns empty list when no prisons are active`() {
    whenever(prisonRegisterClient.getActivePrisons()).thenReturn(emptyList())

    val result = service.getActivePrisons()

    assertThat(result).isEmpty()
  }
}
