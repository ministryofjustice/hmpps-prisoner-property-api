package uk.gov.justice.digital.hmpps.prisonerpropertyapi.service

import org.springframework.stereotype.Service
import uk.gov.justice.digital.hmpps.prisonerpropertyapi.client.PrisonDto
import uk.gov.justice.digital.hmpps.prisonerpropertyapi.client.PrisonRegisterClient

/**
 * Service for accessing prison reference data from the prison-register client. Provides
 * read-only access to prison information for endpoints requiring ROLE_PRISONER_PROPERTY__RO.
 */
@Service
class PrisonRegisterService(
  private val prisonRegisterClient: PrisonRegisterClient,
) {

  /**
   * The active (operational) prisons from prison-register.
   */
  fun getActivePrisons(): List<PrisonDto> = prisonRegisterClient.getActivePrisons()
}
