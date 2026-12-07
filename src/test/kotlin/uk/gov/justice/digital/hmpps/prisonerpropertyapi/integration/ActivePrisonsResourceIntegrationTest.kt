package uk.gov.justice.digital.hmpps.prisonerpropertyapi.integration

import org.junit.jupiter.api.BeforeEach
import org.junit.jupiter.api.Test
import org.springframework.beans.factory.annotation.Autowired
import org.springframework.cache.CacheManager
import uk.gov.justice.digital.hmpps.prisonerpropertyapi.integration.wiremock.PrisonRegisterApiExtension.Companion.prisonRegister

class ActivePrisonsResourceIntegrationTest : IntegrationTestBase() {

  @Autowired
  private lateinit var cacheManager: CacheManager

  @BeforeEach
  fun setUp() {
    cacheManager.cacheNames.forEach { cacheManager.getCache(it)?.clear() }
    prisonRegister.stubGetPrisons()
  }

  @Test
  fun `requires a token`() {
    webTestClient.get().uri("/active-prisons").exchange().expectStatus().isUnauthorized
  }

  @Test
  fun `requires the read-only role`() {
    webTestClient.get().uri("/active-prisons")
      .headers(setAuthorisation(roles = listOf("ROLE_PRISONER_PROPERTY__ADMIN")))
      .exchange().expectStatus().isForbidden
  }

  @Test
  fun `returns list of active prisons`() {
    webTestClient.get().uri("/active-prisons")
      .headers(setAuthorisation(roles = listOf("ROLE_PRISONER_PROPERTY__RO")))
      .exchange().expectStatus().isOk
      .expectBody()
      .jsonPath("$.length()").isEqualTo(2)
      .jsonPath("$[*].prisonId").isArray
      .jsonPath("$[*].prisonName").isArray
  }

  @Test
  fun `accessible with read-only role`() {
    webTestClient.get().uri("/active-prisons")
      .headers(setAuthorisation(roles = listOf("ROLE_PRISONER_PROPERTY__RO")))
      .exchange().expectStatus().isOk
  }
}
