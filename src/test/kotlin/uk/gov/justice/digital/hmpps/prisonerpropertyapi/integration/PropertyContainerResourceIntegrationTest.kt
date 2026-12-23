package uk.gov.justice.digital.hmpps.prisonerpropertyapi.integration

import org.assertj.core.api.Assertions.assertThat
import org.junit.jupiter.api.AfterEach
import org.junit.jupiter.api.BeforeEach
import org.junit.jupiter.api.Test
import org.junit.jupiter.params.ParameterizedTest
import org.junit.jupiter.params.provider.ValueSource
import org.springframework.beans.factory.annotation.Autowired
import org.springframework.cache.CacheManager
import uk.gov.justice.digital.hmpps.prisonerpropertyapi.domain.ActiveAgency
import uk.gov.justice.digital.hmpps.prisonerpropertyapi.domain.ActiveAgencyRepository
import uk.gov.justice.digital.hmpps.prisonerpropertyapi.domain.ContainerType
import uk.gov.justice.digital.hmpps.prisonerpropertyapi.domain.PropertyContainer
import uk.gov.justice.digital.hmpps.prisonerpropertyapi.domain.PropertyContainerRepository
import uk.gov.justice.digital.hmpps.prisonerpropertyapi.domain.PropertyEvent
import uk.gov.justice.digital.hmpps.prisonerpropertyapi.domain.PropertyEventType
import uk.gov.justice.digital.hmpps.prisonerpropertyapi.domain.RemovalOutcome
import uk.gov.justice.digital.hmpps.prisonerpropertyapi.integration.wiremock.HmppsAuthApiExtension.Companion.hmppsAuth
import uk.gov.justice.digital.hmpps.prisonerpropertyapi.integration.wiremock.LocationsApiExtension.Companion.locations
import uk.gov.justice.digital.hmpps.prisonerpropertyapi.integration.wiremock.PersonLocationApiExtension.Companion.personLocation
import uk.gov.justice.digital.hmpps.prisonerpropertyapi.integration.wiremock.PrisonRegisterApiExtension.Companion.prisonRegister
import uk.gov.justice.digital.hmpps.prisonerpropertyapi.integration.wiremock.PrisonerSearchApiExtension.Companion.prisonerSearch
import java.time.LocalDate
import java.time.LocalDateTime
import java.util.UUID

class PropertyContainerResourceIntegrationTest : IntegrationTestBase() {

  @Autowired
  private lateinit var repository: PropertyContainerRepository

  @Autowired
  private lateinit var activeAgencyRepository: ActiveAgencyRepository

  @Autowired
  private lateinit var cacheManager: CacheManager

  private lateinit var containerId: UUID

  @BeforeEach
  fun setUp() {
    // Clear cached lookups (prison names) so each case resolves against its own stub rather than a prior
    // test's cached result.
    cacheManager.cacheNames.forEach { cacheManager.getCache(it)?.clear() }
    containerId = repository.save(seedContainer()).id!!
  }

  @AfterEach
  fun cleanUp() {
    repository.deleteAll()
    activeAgencyRepository.deleteAll()
  }

  @Test
  fun `returns the property containers for a prisoner enriched with names`() {
    hmppsAuth.stubGrantToken()
    prisonerSearch.stubGetPrisoner("A1234BC")
    prisonRegister.stubGetPrisons()
    locations.stubPostLocationsBatch(LOCATION_B.toString())

    webTestClient.get().uri("/property-containers/prisoner/A1234BC")
      .headers(setAuthorisation(roles = listOf("ROLE_PRISONER_PROPERTY__RO")))
      .exchange()
      .expectStatus().isOk
      .expectBody()
      .jsonPath("$.length()").isEqualTo(1)
      .jsonPath("$[0].id").isEqualTo(containerId.toString())
      .jsonPath("$[0].prisonerNumber").isEqualTo("A1234BC")
      .jsonPath("$[0].prisonerName").isEqualTo("JOHN SMITH")
      .jsonPath("$[0].prisonId").isEqualTo("LEI")
      .jsonPath("$[0].prisonName").isEqualTo("Leeds (HMP)")
      // the stubbed prisoner is at MDI, this container is held at LEI - the current establishment is
      // still surfaced even though no property is held there
      .jsonPath("$[0].prisonerCurrentPrisonId").isEqualTo("MDI")
      .jsonPath("$[0].prisonerCurrentPrisonName").isEqualTo("Moorland (HMP & YOI)")
      .jsonPath("$[0].inPrisonersCurrentPrison").isEqualTo(false)
      .jsonPath("$[0].currentSealNumber").isEqualTo("SEAL002")
      // The owner has moved to MDI, so the property needs to follow them - even though nothing on the
      // container's own history records the move.
      .jsonPath("$[0].currentStatus").isEqualTo("DUE_FOR_TRANSFER_OUT")
      .jsonPath("$[0].receivingPrisonId").isEqualTo("MDI")
      .jsonPath("$[0].currentLocation").isEqualTo(LOCATION_B.toString())
      .jsonPath("$[0].locationDescription").isEqualTo("Reception Property Store")
  }

  @Test
  fun `filters the prisoner's containers by status`() {
    hmppsAuth.stubGrantToken()
    prisonerSearch.stubGetPrisoner("A1234BC")
    prisonRegister.stubGetPrisons()
    locations.stubPostLocationsBatch(LOCATION_B.toString())

    webTestClient.get().uri("/property-containers/prisoner/A1234BC?status=DISPOSED")
      .headers(setAuthorisation(roles = listOf("ROLE_PRISONER_PROPERTY__RO")))
      .exchange()
      .expectStatus().isOk
      .expectBody()
      .jsonPath("$.length()").isEqualTo(0)
  }

  @Test
  fun `returns the prison property as a page of prisoners with their enriched containers`() {
    hmppsAuth.stubGrantToken()
    prisonerSearch.stubFindByNumbers("A1234BC" to "MDI")
    prisonRegister.stubGetPrisons()
    locations.stubPostLocationsBatch(LOCATION_B.toString())

    webTestClient.get().uri("/property-containers/prison/LEI")
      .headers(setAuthorisation(roles = listOf("ROLE_PRISONER_PROPERTY__RO")))
      .exchange()
      .expectStatus().isOk
      .expectBody()
      .jsonPath("$.totalElements").isEqualTo(1)
      .jsonPath("$.content.length()").isEqualTo(1)
      .jsonPath("$.content[0].prisonerNumber").isEqualTo("A1234BC")
      .jsonPath("$.content[0].prisonerName").isEqualTo("JOHN SMITH")
      // the prisoner is now at MDI, the property stays at LEI
      .jsonPath("$.content[0].prisonerCurrentPrisonId").isEqualTo("MDI")
      .jsonPath("$.content[0].containers.length()").isEqualTo(1)
      .jsonPath("$.content[0].containers[0].prisonId").isEqualTo("LEI")
      // Same status as the person view gives the same container - the owner has moved on, so it is due to
      // follow them, whatever the container's own history happens to record.
      .jsonPath("$.content[0].containers[0].currentStatus").isEqualTo("DUE_FOR_TRANSFER_OUT")
      .jsonPath("$.content[0].containers[0].currentLocation").isEqualTo(LOCATION_B.toString())
      .jsonPath("$.content[0].containers[0].locationDescription").isEqualTo("Reception Property Store")
      .jsonPath("$.content[0].containers[0].inPrisonersCurrentPrison").isEqualTo(false)
  }

  /**
   * The regression this guards: the person view surfaced stored property as due for return ahead of release
   * while the establishment list and summary still called it stored, so the same container read differently
   * depending on which page you opened. Every surface must now agree - the profile card's counts too, and the
   * status filter, whose disagreeing with the summary tile was the "tile says 100, filter returns nothing" bug.
   */
  @Test
  fun `stored property reads due for return on the person view, the prison list, the summary and the filter before release`() {
    hmppsAuth.stubGrantToken()
    prisonRegister.stubGetPrisons()
    locations.stubPostLocationsBatch(LOCATION_B.toString())
    locations.stubGetBoxLocations("LEI", listOf(Triple(LOCATION_B.toString(), "PROP2", "Box Two")), capacity = 5)
    val releasedTomorrow = LocalDate.now().plusDays(1).toString()
    // The person view resolves the prisoner singly; the list and summary use the bulk lookup. Both carry the
    // confirmed release date, so the same rule applies on every path.
    prisonerSearch.stubGetPrisoner("A1234BC", prisonId = "LEI", confirmedReleaseDate = releasedTomorrow)
    prisonerSearch.stubFindByNumbersWithReleaseDate("A1234BC", "LEI", releasedTomorrow)

    assertStatusAgreesEverywhere("DUE_FOR_RETURN", "$.dueToBeReturned")
  }

  /**
   * The reported bug: for a released prisoner the establishment list said "Stored" and the person page said
   * "Due for transfer out". The container is persisted STORED because no release event ever reached us.
   */
  @Test
  fun `a released prisoner's property reads due for return everywhere`() {
    hmppsAuth.stubGrantToken()
    prisonRegister.stubGetPrisons()
    locations.stubPostLocationsBatch(LOCATION_B.toString())
    locations.stubGetBoxLocations("LEI", listOf(Triple(LOCATION_B.toString(), "PROP2", "Box Two")), capacity = 5)
    prisonerSearch.stubGetPrisoner("A1234BC", prisonId = "OUT", lastMovementTypeCode = "REL")
    prisonerSearch.stubFindByNumbersWithMovement(Triple("A1234BC", "OUT", "REL"))

    assertStatusAgreesEverywhere("DUE_FOR_RETURN", "$.dueToBeReturned")
  }

  @Test
  fun `property for a prisoner who has moved to another prison reads due for transfer out everywhere`() {
    hmppsAuth.stubGrantToken()
    prisonRegister.stubGetPrisons()
    locations.stubPostLocationsBatch(LOCATION_B.toString())
    locations.stubGetBoxLocations("LEI", listOf(Triple(LOCATION_B.toString(), "PROP2", "Box Two")), capacity = 5)
    prisonerSearch.stubGetPrisoner("A1234BC", prisonId = "MDI")
    prisonerSearch.stubFindByNumbers("A1234BC" to "MDI")

    assertStatusAgreesEverywhere("DUE_FOR_TRANSFER_OUT", "$.dueToTransferOut")
  }

  /**
   * The seeded container reads [status] on the person view and the establishment list, is counted by
   * [summaryField], is returned when filtering by that status, and is *not* returned when filtering by any
   * other live status. That last part is what stops a tile counting rows its own filter cannot reach.
   */
  private fun assertStatusAgreesEverywhere(status: String, summaryField: String) {
    webTestClient.get().uri("/property-containers/prisoner/A1234BC")
      .headers(setAuthorisation(roles = listOf("ROLE_PRISONER_PROPERTY__RO")))
      .exchange()
      .expectStatus().isOk
      .expectBody()
      .jsonPath("$[0].currentStatus").isEqualTo(status)

    webTestClient.get().uri("/property-containers/prison/LEI")
      .headers(setAuthorisation(roles = listOf("ROLE_PRISONER_PROPERTY__RO")))
      .exchange()
      .expectStatus().isOk
      .expectBody()
      .jsonPath("$.content[0].containers[0].currentStatus").isEqualTo(status)

    webTestClient.get().uri("/property-containers/prison/LEI/summary")
      .headers(setAuthorisation(roles = listOf("ROLE_PRISONER_PROPERTY__RO")))
      .exchange()
      .expectStatus().isOk
      .expectBody()
      .jsonPath(summaryField).isEqualTo(1)

    // The profile card, seen from the prison holding the container, names its counts as the tiles do.
    webTestClient.get().uri("/property-containers/prisoner/A1234BC/summary?prisonId=LEI")
      .headers(setAuthorisation(roles = listOf("ROLE_PRISONER_PROPERTY__RO")))
      .exchange()
      .expectStatus().isOk
      .expectBody()
      .jsonPath(summaryField).isEqualTo(1)

    listOf("STORED", "DUE_FOR_RETURN", "DUE_FOR_TRANSFER_OUT").forEach { filtered ->
      webTestClient.get().uri("/property-containers/prison/LEI?status=$filtered")
        .headers(setAuthorisation(roles = listOf("ROLE_PRISONER_PROPERTY__RO")))
        .exchange()
        .expectStatus().isOk
        .expectBody()
        .jsonPath("$.totalElements").isEqualTo(if (filtered == status) 1 else 0)
    }
  }

  @Test
  fun `hides removed containers by default but reveals them when their status is requested`() {
    hmppsAuth.stubGrantToken()
    prisonerSearch.stubFindByNumbers("A1234BC" to "LEI")
    prisonRegister.stubGetPrisons()
    locations.stubPostLocationsBatch(LOCATION_B.toString())
    val disposed = seedContainer().apply {
      removalOutcome = uk.gov.justice.digital.hmpps.prisonerpropertyapi.domain.RemovalOutcome.DISPOSED
      removalDate = baseTime.toLocalDate()
      refreshDerivedState()
    }
    repository.save(disposed)

    // default: only the active container is returned (the disposed one is hidden)
    webTestClient.get().uri("/property-containers/prison/LEI")
      .headers(setAuthorisation(roles = listOf("ROLE_PRISONER_PROPERTY__RO")))
      .exchange()
      .expectStatus().isOk
      .expectBody()
      .jsonPath("$.content[0].containers.length()").isEqualTo(1)
      .jsonPath("$.content[0].containers[0].currentStatus").isEqualTo("STORED")

    // requesting DISPOSED reveals the removed container
    webTestClient.get().uri("/property-containers/prison/LEI?status=DISPOSED")
      .headers(setAuthorisation(roles = listOf("ROLE_PRISONER_PROPERTY__RO")))
      .exchange()
      .expectStatus().isOk
      .expectBody()
      .jsonPath("$.content[0].containers.length()").isEqualTo(1)
      .jsonPath("$.content[0].containers[0].currentStatus").isEqualTo("DISPOSED")
  }

  @Test
  fun `filters the prison list by a storage location code or local name resolved against locations-inside-prison`() {
    hmppsAuth.stubGrantToken()
    prisonerSearch.stubFindByNumbers("A1234BC" to "LEI")
    prisonRegister.stubGetPrisons()
    locations.stubPostLocationsBatch(LOCATION_B.toString())
    locations.stubGetBoxLocations("LEI", listOf(Triple(LOCATION_B.toString(), "PB5638", "Reception Property Store")))

    // matching by code returns the container held in that location
    webTestClient.get().uri("/property-containers/prison/LEI?storageLocation=PB5638")
      .headers(setAuthorisation(roles = listOf("ROLE_PRISONER_PROPERTY__RO")))
      .exchange()
      .expectStatus().isOk
      .expectBody()
      .jsonPath("$.totalElements").isEqualTo(1)
      .jsonPath("$.content[0].containers[0].currentLocation").isEqualTo(LOCATION_B.toString())

    // matching by local name resolves to the same box
    webTestClient.get().uri("/property-containers/prison/LEI?storageLocation=Reception Property Store")
      .headers(setAuthorisation(roles = listOf("ROLE_PRISONER_PROPERTY__RO")))
      .exchange()
      .expectStatus().isOk
      .expectBody()
      .jsonPath("$.totalElements").isEqualTo(1)
      .jsonPath("$.content[0].containers[0].currentLocation").isEqualTo(LOCATION_B.toString())

    // a term that resolves to no location returns nothing
    webTestClient.get().uri("/property-containers/prison/LEI?storageLocation=UNKNOWN")
      .headers(setAuthorisation(roles = listOf("ROLE_PRISONER_PROPERTY__RO")))
      .exchange()
      .expectStatus().isOk
      .expectBody()
      .jsonPath("$.totalElements").isEqualTo(0)
  }

  @Test
  fun `filters the prison list by multiple container types`() {
    hmppsAuth.stubGrantToken()
    prisonerSearch.stubFindByNumbers("A1234BC" to "LEI")
    prisonRegister.stubGetPrisons()
    locations.stubPostLocationsBatch(LOCATION_B.toString())
    repository.save(
      containerWithStatus("SEAL-VAL") { containerType = ContainerType.VALUABLES },
    )

    // both types for the same prisoner come back together
    webTestClient.get().uri("/property-containers/prison/LEI?containerType=STANDARD&containerType=VALUABLES")
      .headers(setAuthorisation(roles = listOf("ROLE_PRISONER_PROPERTY__RO")))
      .exchange()
      .expectStatus().isOk
      .expectBody()
      .jsonPath("$.totalElements").isEqualTo(1)
      .jsonPath("$.content[0].containers.length()").isEqualTo(2)

    // narrowing to one type returns only that container
    webTestClient.get().uri("/property-containers/prison/LEI?containerType=VALUABLES")
      .headers(setAuthorisation(roles = listOf("ROLE_PRISONER_PROPERTY__RO")))
      .exchange()
      .expectStatus().isOk
      .expectBody()
      .jsonPath("$.content[0].containers.length()").isEqualTo(1)
      .jsonPath("$.content[0].containers[0].containerType").isEqualTo("VALUABLES")
  }

  @Test
  fun `includeRemoved surfaces removed, returned and disposed containers alongside active ones`() {
    hmppsAuth.stubGrantToken()
    prisonerSearch.stubFindByNumbers("A1234BC" to "LEI")
    prisonRegister.stubGetPrisons()
    locations.stubPostLocationsBatch(LOCATION_B.toString())
    repository.save(
      containerWithStatus("SEAL-DISPOSED") {
        removalOutcome = RemovalOutcome.DISPOSED
        removalDate = baseTime.toLocalDate()
      },
    )
    repository.save(
      containerWithStatus("SEAL-REMOVED") {
        removalOutcome = RemovalOutcome.REMOVED
        removalDate = baseTime.toLocalDate()
      },
    )

    // default hides the disposed and removed containers
    webTestClient.get().uri("/property-containers/prison/LEI")
      .headers(setAuthorisation(roles = listOf("ROLE_PRISONER_PROPERTY__RO")))
      .exchange()
      .expectStatus().isOk
      .expectBody()
      .jsonPath("$.content[0].containers.length()").isEqualTo(1)

    // includeRemoved brings them both back alongside the active one
    webTestClient.get().uri("/property-containers/prison/LEI?includeRemoved=true")
      .headers(setAuthorisation(roles = listOf("ROLE_PRISONER_PROPERTY__RO")))
      .exchange()
      .expectStatus().isOk
      .expectBody()
      .jsonPath("$.content[0].containers.length()").isEqualTo(3)
      .jsonPath("$.content[0].containers[?(@.currentSealNumber == 'SEAL-REMOVED')].currentStatus").isEqualTo("REMOVED")
  }

  @Test
  fun `a seal search finds property that has left storage (MAPB-846)`() {
    hmppsAuth.stubGrantToken()
    prisonerSearch.stubFindByNumbers("A1234BC" to "LEI")
    prisonRegister.stubGetPrisons()
    locations.stubPostLocationsBatch(LOCATION_B.toString())
    locations.stubGetBoxLocations("LEI", listOf(Triple(LOCATION_B.toString(), "PB5638", "Reception Property Store")))
    repository.save(
      containerWithStatus("SEAL-DISPOSED") {
        removalOutcome = RemovalOutcome.DISPOSED
        removalDate = baseTime.toLocalDate()
      },
    )
    repository.save(
      containerWithStatus("SEAL-GONE") {
        removalOutcome = RemovalOutcome.TRANSFERRED
        removalDate = baseTime.toLocalDate()
      },
    )

    // an unfiltered list still hides both - only a search for the seal itself brings one back
    webTestClient.get().uri("/property-containers/prison/LEI")
      .headers(setAuthorisation(roles = listOf("ROLE_PRISONER_PROPERTY__RO")))
      .exchange()
      .expectStatus().isOk
      .expectBody()
      .jsonPath("$.content[0].containers.length()").isEqualTo(1)

    // disposed property is findable by its seal
    webTestClient.get().uri("/property-containers/prison/LEI?query=SEAL-DISPOSED")
      .headers(setAuthorisation(roles = listOf("ROLE_PRISONER_PROPERTY__RO")))
      .exchange()
      .expectStatus().isOk
      .expectBody()
      .jsonPath("$.content[0].containers.length()").isEqualTo(1)
      .jsonPath("$.content[0].containers[0].currentSealNumber").isEqualTo("SEAL-DISPOSED")

    // so is property transferred on, which includeRemoved deliberately never surfaces
    webTestClient.get().uri("/property-containers/prison/LEI?query=SEAL-GONE")
      .headers(setAuthorisation(roles = listOf("ROLE_PRISONER_PROPERTY__RO")))
      .exchange()
      .expectStatus().isOk
      .expectBody()
      .jsonPath("$.content[0].containers.length()").isEqualTo(1)
      .jsonPath("$.content[0].containers[0].currentSealNumber").isEqualTo("SEAL-GONE")

    // and by the explicit seal filter
    webTestClient.get().uri("/property-containers/prison/LEI?sealNumber=SEAL-GONE")
      .headers(setAuthorisation(roles = listOf("ROLE_PRISONER_PROPERTY__RO")))
      .exchange()
      .expectStatus().isOk
      .expectBody()
      .jsonPath("$.content[0].containers.length()").isEqualTo(1)
  }

  @Test
  fun `a seal search that has left storage still respects an explicit status filter (MAPB-846)`() {
    hmppsAuth.stubGrantToken()
    prisonerSearch.stubFindByNumbers("A1234BC" to "LEI")
    prisonRegister.stubGetPrisons()
    locations.stubPostLocationsBatch(LOCATION_B.toString())
    locations.stubGetBoxLocations("LEI", listOf(Triple(LOCATION_B.toString(), "PB5638", "Reception Property Store")))
    repository.save(
      containerWithStatus("SEAL-DISPOSED") {
        removalOutcome = RemovalOutcome.DISPOSED
        removalDate = baseTime.toLocalDate()
      },
    )

    // narrowing to a status is the user narrowing deliberately, so the seal search does not widen past it
    webTestClient.get().uri("/property-containers/prison/LEI?query=SEAL-DISPOSED&status=STORED")
      .headers(setAuthorisation(roles = listOf("ROLE_PRISONER_PROPERTY__RO")))
      .exchange()
      .expectStatus().isOk
      .expectBody()
      .jsonPath("$.totalElements").isEqualTo(0)
  }

  @Test
  fun `a location search is not widened to property that has left storage (MAPB-846)`() {
    hmppsAuth.stubGrantToken()
    prisonerSearch.stubFindByNumbers("A1234BC" to "LEI")
    prisonRegister.stubGetPrisons()
    locations.stubPostLocationsBatch(LOCATION_B.toString())
    locations.stubGetBoxLocations("LEI", listOf(Triple(LOCATION_B.toString(), "PB5638", "Reception Property Store")))
    repository.save(
      containerWithStatus("SEAL-DISPOSED") {
        removalOutcome = RemovalOutcome.DISPOSED
        removalDate = baseTime.toLocalDate()
      },
    )

    // only a seal names one box and asks where it went; a location term keeps its ordinary meaning
    webTestClient.get().uri("/property-containers/prison/LEI?query=PB5638")
      .headers(setAuthorisation(roles = listOf("ROLE_PRISONER_PROPERTY__RO")))
      .exchange()
      .expectStatus().isOk
      .expectBody()
      .jsonPath("$.content[0].containers.length()").isEqualTo(1)
      .jsonPath("$.content[0].containers[0].currentSealNumber").isEqualTo("SEAL002")
  }

  @Test
  fun `free-text query matches part of a seal number (MAPB-856)`() {
    hmppsAuth.stubGrantToken()
    prisonerSearch.stubFindByNumbers("A1234BC" to "LEI")
    prisonRegister.stubGetPrisons()
    locations.stubPostLocationsBatch(LOCATION_B.toString())
    locations.stubGetBoxLocations("LEI", listOf(Triple(LOCATION_B.toString(), "PB5638", "Reception Property Store")))

    // the seed container's seal is SEAL002 - staff reading part of it off a box still find the record
    webTestClient.get().uri("/property-containers/prison/LEI?query=AL002")
      .headers(setAuthorisation(roles = listOf("ROLE_PRISONER_PROPERTY__RO")))
      .exchange()
      .expectStatus().isOk
      .expectBody()
      .jsonPath("$.totalElements").isEqualTo(1)
      .jsonPath("$.content[0].containers[0].currentSealNumber").isEqualTo("SEAL002")

    // case does not matter either
    webTestClient.get().uri("/property-containers/prison/LEI?query=al00")
      .headers(setAuthorisation(roles = listOf("ROLE_PRISONER_PROPERTY__RO")))
      .exchange()
      .expectStatus().isOk
      .expectBody()
      .jsonPath("$.totalElements").isEqualTo(1)

    // a partial term matching no seal, prisoner number or location still returns nothing
    webTestClient.get().uri("/property-containers/prison/LEI?query=ZZZZ")
      .headers(setAuthorisation(roles = listOf("ROLE_PRISONER_PROPERTY__RO")))
      .exchange()
      .expectStatus().isOk
      .expectBody()
      .jsonPath("$.totalElements").isEqualTo(0)
  }

  @Test
  fun `filters the prison list by a partial storage location (MAPB-856)`() {
    hmppsAuth.stubGrantToken()
    prisonerSearch.stubFindByNumbers("A1234BC" to "LEI")
    prisonRegister.stubGetPrisons()
    locations.stubPostLocationsBatch(LOCATION_B.toString())
    locations.stubGetBoxLocations("LEI", listOf(Triple(LOCATION_B.toString(), "PB5638", "Reception Property Store")))

    // part of the code
    webTestClient.get().uri("/property-containers/prison/LEI?storageLocation=5638")
      .headers(setAuthorisation(roles = listOf("ROLE_PRISONER_PROPERTY__RO")))
      .exchange()
      .expectStatus().isOk
      .expectBody()
      .jsonPath("$.totalElements").isEqualTo(1)
      .jsonPath("$.content[0].containers[0].currentLocation").isEqualTo(LOCATION_B.toString())

    // part of the local name
    webTestClient.get().uri("/property-containers/prison/LEI?storageLocation=property")
      .headers(setAuthorisation(roles = listOf("ROLE_PRISONER_PROPERTY__RO")))
      .exchange()
      .expectStatus().isOk
      .expectBody()
      .jsonPath("$.totalElements").isEqualTo(1)
      .jsonPath("$.content[0].containers[0].currentLocation").isEqualTo(LOCATION_B.toString())

    // and the free-text search resolves a partial location the same way
    webTestClient.get().uri("/property-containers/prison/LEI?query=property sto")
      .headers(setAuthorisation(roles = listOf("ROLE_PRISONER_PROPERTY__RO")))
      .exchange()
      .expectStatus().isOk
      .expectBody()
      .jsonPath("$.totalElements").isEqualTo(1)
  }

  @Test
  fun `free-text query matches a seal number across the prison list`() {
    hmppsAuth.stubGrantToken()
    prisonerSearch.stubFindByNumbers("A1234BC" to "LEI")
    prisonRegister.stubGetPrisons()
    locations.stubPostLocationsBatch(LOCATION_B.toString())
    locations.stubGetBoxLocations("LEI", listOf(Triple(LOCATION_B.toString(), "PB5638", "Reception Property Store")))

    // the seed container's seal is SEAL002
    webTestClient.get().uri("/property-containers/prison/LEI?query=SEAL002")
      .headers(setAuthorisation(roles = listOf("ROLE_PRISONER_PROPERTY__RO")))
      .exchange()
      .expectStatus().isOk
      .expectBody()
      .jsonPath("$.totalElements").isEqualTo(1)
      .jsonPath("$.content[0].containers[0].currentSealNumber").isEqualTo("SEAL002")

    // a term matching no prisoner number, seal or location returns nothing
    webTestClient.get().uri("/property-containers/prison/LEI?query=NO-SUCH-TERM")
      .headers(setAuthorisation(roles = listOf("ROLE_PRISONER_PROPERTY__RO")))
      .exchange()
      .expectStatus().isOk
      .expectBody()
      .jsonPath("$.totalElements").isEqualTo(0)
  }

  @Test
  fun `returns a property container by id`() {
    webTestClient.get().uri("/property-containers/{id}", containerId)
      .headers(setAuthorisation(roles = listOf("ROLE_PRISONER_PROPERTY__RO")))
      .exchange()
      .expectStatus().isOk
      .expectBody()
      .jsonPath("$.id").isEqualTo(containerId.toString())
      .jsonPath("$.containerType").isEqualTo("STANDARD")
  }

  @Test
  fun `returns not found for an unknown id`() {
    webTestClient.get().uri("/property-containers/{id}", UUID.randomUUID())
      .headers(setAuthorisation(roles = listOf("ROLE_PRISONER_PROPERTY__RO")))
      .exchange()
      .expectStatus().isNotFound
  }

  @Test
  fun `returns a container's events newest first`() {
    prisonRegister.stubGetPrisons()

    webTestClient.get().uri("/property-containers/{id}/events", containerId)
      .headers(setAuthorisation(roles = listOf("ROLE_PRISONER_PROPERTY__RO")))
      .exchange()
      .expectStatus().isOk
      .expectBody()
      .jsonPath("$.length()").isEqualTo(3)
      .jsonPath("$[0].eventType").isEqualTo("MOVED")
      .jsonPath("$[0].toInternalLocationId").isEqualTo(LOCATION_B.toString())
      // the container type is snapshotted on every event
      .jsonPath("$[0].containerType").isEqualTo("STANDARD")
      .jsonPath("$[2].containerType").isEqualTo("STANDARD")
      .jsonPath("$[1].eventType").isEqualTo("SEAL_CHANGED")
      .jsonPath("$[1].sealNumber").isEqualTo("SEAL002")
      .jsonPath("$[2].eventType").isEqualTo("CREATED_SEALED")
      .jsonPath("$[2].sealNumber").isEqualTo("SEAL001")
      .jsonPath("$[2].eventUserId").isEqualTo("USER1")
  }

  @Test
  fun `returns not found for the events of an unknown container`() {
    webTestClient.get().uri("/property-containers/{id}/events", UUID.randomUUID())
      .headers(setAuthorisation(roles = listOf("ROLE_PRISONER_PROPERTY__RO")))
      .exchange()
      .expectStatus().isNotFound
  }

  @Test
  fun `events returns forbidden without the read role`() {
    webTestClient.get().uri("/property-containers/{id}/events", containerId)
      .headers(setAuthorisation(roles = listOf("ROLE_WRONG")))
      .exchange()
      .expectStatus().isForbidden
  }

  @Test
  fun `events returns unauthorized when no token is presented`() {
    webTestClient.get().uri("/property-containers/{id}/events", containerId)
      .exchange()
      .expectStatus().isUnauthorized
  }

  @Test
  fun `returns a prisoner's whole-property timeline newest first with resolved names`() {
    hmppsAuth.stubGrantToken()
    prisonerSearch.stubGetPrisoner("A1234BC")
    prisonRegister.stubGetPrisons()
    // Distinct names so the assertions can tell where the container was at each event from where it is now.
    locations.stubPostLocationsBatchNamed(
      LOCATION_A.toString() to "Old Property Store",
      LOCATION_B.toString() to "Reception Property Store",
    )
    // Admission and transfer-in movement rows are sourced from person-location-api. Only two are kept: the Leeds
    // admission that began the stay in which the containers were stored, and the transfer in to Moorland, where
    // the prisoner is now. The earlier Leeds stay and the old Moorland admission explain no property.
    personLocation.stubGetTimeline(
      "A1234BC",
      listOf("LEI" to "2025-06-01T09:00:00"),
      listOf("MDI" to "2025-09-01T09:00:00"),
      listOf("LEI" to "2025-12-01T09:00:00", "MDI" to "2026-06-01T10:00:00"),
    )
    // A second container for the same prisoner: created, the prisoner then moved to MDI (received),
    // and it was finally transferred out. Its seal never changes, so every item shows SN880032.
    repository.save(transferredContainer())

    webTestClient.get().uri("/property-containers/prisoner/A1234BC/events")
      .headers(setAuthorisation(roles = listOf("ROLE_PRISONER_PROPERTY__RO")))
      .exchange()
      .expectStatus().isOk
      .expectBody()
      // 3 seed events + 3 transferred-container events + 2 relevant arrivals
      .jsonPath("$.length()").isEqualTo(8)
      // newest first: the transfer in to Moorland, kept because it is where the prisoner is now
      .jsonPath("$[0].itemType").isEqualTo("PRISONER_MOVEMENT")
      .jsonPath("$[0].movementKind").isEqualTo("TRANSFER_IN")
      .jsonPath("$[0].toPrisonName").isEqualTo("Moorland (HMP & YOI)")
      .jsonPath("$[0].systemGenerated").isEqualTo(true)
      // then the container events, newest first. The container is NOW at Moorland (its current prisonId), but the
      // transfer happened at Leeds - so the acting establishment stays Leeds and only the destination is Moorland.
      .jsonPath("$[1].itemType").isEqualTo("CONTAINER_EVENT")
      .jsonPath("$[1].eventType").isEqualTo("TRANSFERRED")
      .jsonPath("$[1].eventStatus").isEqualTo("TRANSFER")
      .jsonPath("$[1].actingEstablishmentName").isEqualTo("Leeds (HMP)")
      .jsonPath("$[1].toPrisonName").isEqualTo("Moorland (HMP & YOI)")
      .jsonPath("$[1].sealNumber").isEqualTo("SN880032")
      // the received ("due for transfer out") event also happened at Leeds - it keeps Leeds, not the current Moorland
      .jsonPath("$[2].itemType").isEqualTo("CONTAINER_EVENT")
      .jsonPath("$[2].eventType").isEqualTo("PRISONER_RECEIVED")
      .jsonPath("$[2].eventStatus").isEqualTo("DUE_FOR_TRANSFER_OUT")
      .jsonPath("$[2].actingEstablishmentName").isEqualTo("Leeds (HMP)")
      // and the original creation at Leeds still reads Leeds after the transfer (the bug relabelled it Moorland)
      .jsonPath("$[3].eventType").isEqualTo("CREATED_SEALED")
      .jsonPath("$[3].actingEstablishmentName").isEqualTo("Leeds (HMP)")
      .jsonPath("$[3].toPrisonName").isEqualTo("Leeds (HMP)")
      // the later move shows the destination it moved to
      .jsonPath("$[4].eventType").isEqualTo("MOVED")
      .jsonPath("$[4].containerLocationDescription").isEqualTo("Reception Property Store")
      // the seed container's creation. Every detail is as at that event, so the expandable details show the
      // original seal - not the later SEAL002 the container carries now - and the location it was created in,
      // not the one it was later moved to.
      .jsonPath("$[6].eventType").isEqualTo("CREATED_SEALED")
      .jsonPath("$[6].sealNumber").isEqualTo("SEAL001")
      .jsonPath("$[6].containerSealNumber").isEqualTo("SEAL001")
      .jsonPath("$[6].containerLocationDescription").isEqualTo("Old Property Store")
      // oldest item is the admission to Leeds that began the stay in which the property was stored
      .jsonPath("$[7].itemType").isEqualTo("PRISONER_MOVEMENT")
      .jsonPath("$[7].movementKind").isEqualTo("ADMISSION")
      .jsonPath("$[7].toPrisonName").isEqualTo("Leeds (HMP)")
      .jsonPath("$[7].eventDateTime").isEqualTo("2025-12-01T09:00:00")
  }

  @Test
  fun `timeline puts COMBINED source events before CREATED_SEALED at the same timestamp`() {
    hmppsAuth.stubGrantToken()
    prisonerSearch.stubGetPrisoner("A1234BC")
    prisonRegister.stubGetPrisons()
    personLocation.stubGetTimeline("A1234BC")
    repository.deleteAll()

    val combinedAt = baseTime.plusDays(1)
    val destination = containerWithStatus("NEWSEAL") {}.apply {
      events.clear()
      events.add(PropertyEvent(this, PropertyEventType.CREATED_SEALED, combinedAt, "USER1", sealNumber = "NEWSEAL", toPrisonId = "LEI"))
      refreshDerivedState()
    }
    val destinationId = repository.save(destination).id!!
    listOf("SEALA", "SEALB").forEach { seal ->
      val source = containerWithStatus(seal) {}.apply {
        events.add(PropertyEvent(this, PropertyEventType.COMBINED, combinedAt, "USER1", eventDate = combinedAt.toLocalDate(), relatedContainerId = destinationId))
        removalOutcome = RemovalOutcome.COMBINED
        removalDate = combinedAt.toLocalDate()
        refreshDerivedState()
      }
      repository.save(source)
    }

    webTestClient.get().uri("/property-containers/prisoner/A1234BC/events")
      .headers(setAuthorisation(roles = listOf("ROLE_PRISONER_PROPERTY__RO")))
      .exchange()
      .expectStatus().isOk
      .expectBody()
      .jsonPath("$[0].eventType").isEqualTo("COMBINED")
      .jsonPath("$[1].eventType").isEqualTo("COMBINED")
      .jsonPath("$[2].eventType").isEqualTo("CREATED_SEALED")
      .jsonPath("$[2].containerId").isEqualTo(destinationId.toString())
  }

  @Test
  fun `timeline shows each container event's type as at that event, not the container's current type`() {
    hmppsAuth.stubGrantToken()
    prisonerSearch.stubGetPrisoner("A1234BC")
    prisonRegister.stubGetPrisons()
    locations.stubPostLocationsBatch(LOCATION_A.toString())
    personLocation.stubGetTimeline("A1234BC")
    // Replace the seed with a container created STANDARD and later changed to EXCESS, staying in the same
    // location throughout - the scenario that showed the original "added to storage" entry as EXCESS.
    repository.deleteAll()
    repository.save(retypedContainer())

    webTestClient.get().uri("/property-containers/prisoner/A1234BC/events")
      .headers(setAuthorisation(roles = listOf("ROLE_PRISONER_PROPERTY__RO")))
      .exchange()
      .expectStatus().isOk
      .expectBody()
      .jsonPath("$.length()").isEqualTo(2)
      // newest first: the type change itself carries the new type, and names what it changed from
      .jsonPath("$[0].eventType").isEqualTo("CONTAINER_TYPE_CHANGE")
      .jsonPath("$[0].containerType").isEqualTo("EXCESS")
      .jsonPath("$[0].previousContainerType").isEqualTo("STANDARD")
      // and the creation that predates it still reads STANDARD, with nothing to have changed from
      .jsonPath("$[1].eventType").isEqualTo("CREATED_SEALED")
      .jsonPath("$[1].containerType").isEqualTo("STANDARD")
      .jsonPath("$[1].previousContainerType").doesNotExist()
  }

  @Test
  fun `container history names what a property type was changed from`() {
    hmppsAuth.stubGrantToken()
    prisonRegister.stubGetPrisons()
    repository.deleteAll()
    val id = repository.save(retypedContainer()).id!!

    webTestClient.get().uri("/property-containers/{id}/events", id)
      .headers(setAuthorisation(roles = listOf("ROLE_PRISONER_PROPERTY__RO")))
      .exchange()
      .expectStatus().isOk
      .expectBody()
      .jsonPath("$.length()").isEqualTo(2)
      .jsonPath("$[0].eventType").isEqualTo("CONTAINER_TYPE_CHANGE")
      .jsonPath("$[0].containerType").isEqualTo("EXCESS")
      .jsonPath("$[0].previousContainerType").isEqualTo("STANDARD")
      // the oldest event has no predecessor to have changed from
      .jsonPath("$[1].previousContainerType").doesNotExist()
  }

  @Test
  fun `timeline shows the arrival at the current prison even for a prisoner with no property`() {
    hmppsAuth.stubGrantToken()
    prisonerSearch.stubGetPrisoner("A1234BC") // currently at Moorland
    prisonRegister.stubGetPrisons()
    personLocation.stubGetTimeline(
      "A1234BC",
      listOf("LEI" to "2025-11-01T09:00:00"), // held no property and not where they are now
      listOf("MDI" to "2026-02-01T09:00:00"), // an earlier stay at the current prison
      listOf("MDI" to "2026-05-01T09:00:00"), // the current stay
    )
    // No property saved for A1234BC beyond the seed - remove it so the person is property-less.
    repository.deleteAll()

    webTestClient.get().uri("/property-containers/prisoner/A1234BC/events")
      .headers(setAuthorisation(roles = listOf("ROLE_PRISONER_PROPERTY__RO")))
      .exchange()
      .expectStatus().isOk
      .expectBody()
      // just the latest arrival at the current prison, so the timeline is not empty when the person has no property
      .jsonPath("$.length()").isEqualTo(1)
      .jsonPath("$[0].itemType").isEqualTo("PRISONER_MOVEMENT")
      .jsonPath("$[0].movementKind").isEqualTo("ADMISSION")
      .jsonPath("$[0].toPrisonName").isEqualTo("Moorland (HMP & YOI)")
      .jsonPath("$[0].eventDateTime").isEqualTo("2026-05-01T09:00:00")
  }

  @Test
  fun `timeline includes a DPS-first-used marker for a held establishment switched on in DPS`() {
    hmppsAuth.stubGrantToken()
    prisonerSearch.stubGetPrisoner("A1234BC")
    prisonRegister.stubGetPrisons()
    locations.stubPostLocationsBatch(LOCATION_B.toString())
    personLocation.stubGetTimeline("A1234BC")
    // LEI (where the seeded container is held) was switched on in DPS on 2026-03-01; the marker sits at that
    // date, which is newer than the seed container's events (2026-01-01), so it leads the newest-first list.
    activeAgencyRepository.save(ActiveAgency("LEI", active = true, updatedAt = LocalDateTime.parse("2026-03-01T09:00:00"), updatedBy = "ADMIN"))

    webTestClient.get().uri("/property-containers/prisoner/A1234BC/events")
      .headers(setAuthorisation(roles = listOf("ROLE_PRISONER_PROPERTY__RO")))
      .exchange()
      .expectStatus().isOk
      .expectBody()
      // 3 seed-container events + 1 DPS-first-used marker for Leeds
      .jsonPath("$.length()").isEqualTo(4)
      .jsonPath("$[0].itemType").isEqualTo("DPS_FIRST_USED")
      .jsonPath("$[0].toPrisonName").isEqualTo("Leeds (HMP)")
      .jsonPath("$[0].eventDate").isEqualTo("2026-03-01")
      .jsonPath("$[0].systemGenerated").isEqualTo(true)
  }

  @Test
  fun `timeline omits the DPS-first-used marker for a property-less prisoner even when the prison is active`() {
    hmppsAuth.stubGrantToken()
    prisonerSearch.stubGetPrisoner("A1234BC")
    prisonRegister.stubGetPrisons()
    personLocation.stubGetTimeline("A1234BC")
    activeAgencyRepository.save(ActiveAgency("LEI", active = true, updatedAt = LocalDateTime.parse("2026-03-01T09:00:00"), updatedBy = "ADMIN"))
    repository.deleteAll() // property-less: the DPS marker is scoped to establishments the person holds property at

    webTestClient.get().uri("/property-containers/prisoner/A1234BC/events")
      .headers(setAuthorisation(roles = listOf("ROLE_PRISONER_PROPERTY__RO")))
      .exchange()
      .expectStatus().isOk
      .expectBody()
      .jsonPath("$.length()").isEqualTo(0)
  }

  @Test
  fun `timeline labels each arrival with the receiving prison's property system (DPS on or after rollout, else NOMIS)`() {
    hmppsAuth.stubGrantToken()
    prisonerSearch.stubGetPrisoner("A1234BC", prisonId = "LEI")
    prisonRegister.stubGetPrisons()
    locations.stubPostLocationsBatch(LOCATION_B.toString())
    // Leeds went live on DPS on 2026-03-01.
    activeAgencyRepository.save(ActiveAgency("LEI", active = true, updatedAt = LocalDateTime.parse("2026-03-01T09:00:00"), updatedBy = "ADMIN"))
    personLocation.stubGetTimeline(
      "A1234BC",
      listOf(
        // before Leeds' rollout -> NOMIS; kept as it began the stay in which the seed container was stored
        "LEI" to "2025-12-01T09:00:00",
        "MDI" to "2026-02-01T09:00:00",
        // after Leeds' rollout -> DPS; kept as the arrival at the current prison
        "LEI" to "2026-07-01T09:00:00",
      ),
    )

    webTestClient.get().uri("/property-containers/prisoner/A1234BC/events")
      .headers(setAuthorisation(roles = listOf("ROLE_PRISONER_PROPERTY__RO")))
      .exchange()
      .expectStatus().isOk
      .expectBody()
      // 3 seed events + the DPS-first-used marker + 2 arrivals
      .jsonPath("$.length()").isEqualTo(6)
      // newest first
      .jsonPath("$[0].movementKind").isEqualTo("TRANSFER_IN")
      .jsonPath("$[0].toPrisonName").isEqualTo("Leeds (HMP)")
      .jsonPath("$[0].propertySystem").isEqualTo("DPS")
      .jsonPath("$[5].movementKind").isEqualTo("ADMISSION")
      .jsonPath("$[5].toPrisonName").isEqualTo("Leeds (HMP)")
      .jsonPath("$[5].propertySystem").isEqualTo("NOMIS")
  }

  @Test
  fun `timeline leaves out repeated arrivals that explain no property`() {
    hmppsAuth.stubGrantToken()
    prisonerSearch.stubGetPrisoner("A1234BC") // currently at Moorland
    prisonRegister.stubGetPrisons()
    locations.stubPostLocationsBatch(LOCATION_B.toString())
    // The seed container was stored at Leeds on 2026-01-01.
    personLocation.stubGetTimeline(
      "A1234BC",
      listOf("LEI" to "2025-06-01T09:00:00"), // an earlier Leeds stay - dropped
      listOf(
        "LEI" to "2025-09-01T09:00:00", // another earlier Leeds stay - dropped
        "MDI" to "2025-10-01T09:00:00", // an earlier transfer in to the current prison - dropped
      ),
      listOf(
        "LEI" to "2025-12-01T09:00:00", // began the stay in which the container was stored - kept
        "LEI" to "2025-12-01T09:00:00", // the same stay repeated - dropped
      ),
      listOf("LEI" to "2026-02-01T09:00:00"), // a later Leeds stay with no property handled - dropped
      listOf("MDI" to "2026-04-01T09:00:00"), // the current stay - kept
    )

    webTestClient.get().uri("/property-containers/prisoner/A1234BC/events")
      .headers(setAuthorisation(roles = listOf("ROLE_PRISONER_PROPERTY__RO")))
      .exchange()
      .expectStatus().isOk
      .expectBody()
      // 3 seed events + 2 arrivals
      .jsonPath("$.length()").isEqualTo(5)
      .jsonPath("$[0].itemType").isEqualTo("PRISONER_MOVEMENT")
      .jsonPath("$[0].toPrisonName").isEqualTo("Moorland (HMP & YOI)")
      .jsonPath("$[0].eventDateTime").isEqualTo("2026-04-01T09:00:00")
      .jsonPath("$[4].itemType").isEqualTo("PRISONER_MOVEMENT")
      .jsonPath("$[4].toPrisonName").isEqualTo("Leeds (HMP)")
      .jsonPath("$[4].movementKind").isEqualTo("ADMISSION")
      .jsonPath("$[4].eventDateTime").isEqualTo("2025-12-01T09:00:00")
  }

  @ParameterizedTest
  @ValueSource(ints = [403, 404, 503])
  fun `timeline still shows the property events when person-location-api returns an error`(status: Int) {
    hmppsAuth.stubGrantToken()
    prisonerSearch.stubGetPrisoner("A1234BC")
    prisonRegister.stubGetPrisons()
    locations.stubPostLocationsBatch(LOCATION_B.toString())
    personLocation.stubGetTimelineError("A1234BC", status)

    webTestClient.get().uri("/property-containers/prisoner/A1234BC/events")
      .headers(setAuthorisation(roles = listOf("ROLE_PRISONER_PROPERTY__RO")))
      .exchange()
      .expectStatus().isOk
      .expectBody()
      // the 3 seed events, with no arrivals
      .jsonPath("$.length()").isEqualTo(3)
      .jsonPath("$[?(@.itemType == 'PRISONER_MOVEMENT')]").isEmpty
  }

  @Test
  fun `timeline keeps the arrival for each stay in which property was handled, and none for a released prisoner's last prison`() {
    hmppsAuth.stubGrantToken()
    // Released: there is no current prison, so the last admission explains nothing on its own.
    prisonerSearch.stubGetPrisoner("A1234BC", prisonId = "OUT", lastMovementTypeCode = "REL")
    prisonRegister.stubGetPrisons()
    locations.stubPostLocationsBatch(LOCATION_B.toString())
    // A second container stored at Leeds in a later stay than the seed container (2026-01-01).
    val laterStay = PropertyContainer(
      prisonerNumber = "A1234BC",
      prisonId = "LEI",
      containerType = ContainerType.STANDARD,
      createdByUserId = "USER1",
      currentSealNumber = "SEAL020",
    )
    laterStay.events.add(
      PropertyEvent(laterStay, PropertyEventType.CREATED_SEALED, baseTime.plusMonths(6), "USER1", sealNumber = "SEAL020", toPrisonId = "LEI"),
    )
    laterStay.refreshDerivedState()
    repository.save(laterStay)
    personLocation.stubGetTimeline(
      "A1234BC",
      listOf("LEI" to "2025-12-01T09:00:00"), // began the seed container's stay - kept
      listOf("LEI" to "2026-06-15T09:00:00"), // began the later container's stay - kept
      listOf("MDI" to "2026-08-01T09:00:00"), // the last prison before release, with no property - dropped
    )

    webTestClient.get().uri("/property-containers/prisoner/A1234BC/events")
      .headers(setAuthorisation(roles = listOf("ROLE_PRISONER_PROPERTY__RO")))
      .exchange()
      .expectStatus().isOk
      .expectBody()
      // 3 seed events + 1 later-container event + 2 Leeds arrivals
      .jsonPath("$.length()").isEqualTo(6)
      .jsonPath("$[0].eventType").isEqualTo("CREATED_SEALED")
      .jsonPath("$[0].sealNumber").isEqualTo("SEAL020")
      .jsonPath("$[1].itemType").isEqualTo("PRISONER_MOVEMENT")
      .jsonPath("$[1].movementKind").isEqualTo("ADMISSION")
      .jsonPath("$[1].eventDateTime").isEqualTo("2026-06-15T09:00:00")
      .jsonPath("$[5].itemType").isEqualTo("PRISONER_MOVEMENT")
      .jsonPath("$[5].movementKind").isEqualTo("ADMISSION")
      .jsonPath("$[5].eventDateTime").isEqualTo("2025-12-01T09:00:00")
  }

  @Test
  fun `timeline includes a scheduled-for-release marker, preferring the confirmed release date`() {
    hmppsAuth.stubGrantToken()
    // Confirmed date is preferred over the conditional (sentence-calculated) one.
    prisonerSearch.stubGetPrisoner("A1234BC", confirmedReleaseDate = "2026-08-12", conditionalReleaseDate = "2026-05-01")
    prisonRegister.stubGetPrisons()
    locations.stubPostLocationsBatch(LOCATION_B.toString())

    webTestClient.get().uri("/property-containers/prisoner/A1234BC/events")
      .headers(setAuthorisation(roles = listOf("ROLE_PRISONER_PROPERTY__RO")))
      .exchange()
      .expectStatus().isOk
      .expectBody()
      // 3 seed events + 1 synthesised scheduled-for-release marker
      .jsonPath("$.length()").isEqualTo(4)
      // the release date is in the future, so the marker sits at the top of the newest-first list
      .jsonPath("$[0].itemType").isEqualTo("SCHEDULED_FOR_RELEASE")
      .jsonPath("$[0].eventDate").isEqualTo("2026-08-12")
      .jsonPath("$[0].prisonerName").isEqualTo("JOHN SMITH")
      .jsonPath("$[0].systemGenerated").isEqualTo(true)
  }

  @Test
  fun `timeline falls back to the conditional release date when there is no confirmed date`() {
    hmppsAuth.stubGrantToken()
    prisonerSearch.stubGetPrisoner("A1234BC", conditionalReleaseDate = "2026-09-01")
    prisonRegister.stubGetPrisons()
    locations.stubPostLocationsBatch(LOCATION_B.toString())

    webTestClient.get().uri("/property-containers/prisoner/A1234BC/events")
      .headers(setAuthorisation(roles = listOf("ROLE_PRISONER_PROPERTY__RO")))
      .exchange()
      .expectStatus().isOk
      .expectBody()
      .jsonPath("$.length()").isEqualTo(4)
      .jsonPath("$[0].itemType").isEqualTo("SCHEDULED_FOR_RELEASE")
      .jsonPath("$[0].eventDate").isEqualTo("2026-09-01")
  }

  @Test
  fun `timeline omits the scheduled-for-release marker once the prisoner has actually been released`() {
    hmppsAuth.stubGrantToken()
    // Released (prisonId OUT + REL): the real release is already recorded, so no forward-looking marker.
    prisonerSearch.stubGetPrisoner("A1234BC", prisonId = "OUT", lastMovementTypeCode = "REL", confirmedReleaseDate = "2026-08-12")
    prisonRegister.stubGetPrisons()
    locations.stubPostLocationsBatch(LOCATION_B.toString())

    webTestClient.get().uri("/property-containers/prisoner/A1234BC/events")
      .headers(setAuthorisation(roles = listOf("ROLE_PRISONER_PROPERTY__RO")))
      .exchange()
      .expectStatus().isOk
      .expectBody()
      // only the 3 seed container events - no synthesised marker
      .jsonPath("$.length()").isEqualTo(3)
      .jsonPath("$[0].itemType").isEqualTo("CONTAINER_EVENT")
      .jsonPath("$[1].itemType").isEqualTo("CONTAINER_EVENT")
      .jsonPath("$[2].itemType").isEqualTo("CONTAINER_EVENT")
  }

  @Test
  fun `timeline is empty for a prisoner with no property and no movements`() {
    hmppsAuth.stubGrantToken()
    prisonRegister.stubGetPrisons()
    prisonerSearch.stubGetPrisonerNotFound("Z9999ZZ")
    personLocation.stubGetTimeline("Z9999ZZ")

    webTestClient.get().uri("/property-containers/prisoner/Z9999ZZ/events")
      .headers(setAuthorisation(roles = listOf("ROLE_PRISONER_PROPERTY__RO")))
      .exchange()
      .expectStatus().isOk
      .expectBody()
      .jsonPath("$.length()").isEqualTo(0)
  }

  @Test
  fun `timeline returns bad request when the prisoner number is invalid`() {
    webTestClient.get().uri("/property-containers/prisoner/INVALID/events")
      .headers(setAuthorisation(roles = listOf("ROLE_PRISONER_PROPERTY__RO")))
      .exchange()
      .expectStatus().isBadRequest
  }

  @Test
  fun `timeline returns forbidden without the read role`() {
    webTestClient.get().uri("/property-containers/prisoner/A1234BC/events")
      .headers(setAuthorisation(roles = listOf("ROLE_WRONG")))
      .exchange()
      .expectStatus().isForbidden
  }

  @Test
  fun `timeline returns unauthorized when no token is presented`() {
    webTestClient.get().uri("/property-containers/prisoner/A1234BC/events")
      .exchange()
      .expectStatus().isUnauthorized
  }

  @Test
  fun `returns unauthorized when no token is presented`() {
    webTestClient.get().uri("/property-containers/prisoner/A1234BC")
      .exchange()
      .expectStatus().isUnauthorized
  }

  @Test
  fun `returns forbidden when the wrong role is presented`() {
    webTestClient.get().uri("/property-containers/prisoner/A1234BC")
      .headers(setAuthorisation(roles = listOf("ROLE_WRONG")))
      .exchange()
      .expectStatus().isForbidden
  }

  @Test
  fun `returns bad request when the prisoner number is invalid`() {
    webTestClient.get().uri("/property-containers/prisoner/INVALID")
      .headers(setAuthorisation(roles = listOf("ROLE_PRISONER_PROPERTY__RO")))
      .exchange()
      .expectStatus().isBadRequest
  }

  @Test
  fun `returns bad request when the prison id is invalid`() {
    webTestClient.get().uri("/property-containers/prison/ZZZ")
      .headers(setAuthorisation(roles = listOf("ROLE_PRISONER_PROPERTY__RO")))
      .exchange()
      .expectStatus().isBadRequest
  }

  @Test
  fun `returns the prison's box locations with container counts, alphabetically by default`() {
    // the seeded container's current location is LOCATION_B
    hmppsAuth.stubGrantToken()
    locations.stubGetBoxLocations(
      "LEI",
      listOf(
        Triple(LOCATION_B.toString(), "PROP2", "Box Two"),
        Triple(LOCATION_A.toString(), "PROP1", "Box One"),
        Triple(EMPTY_BOX.toString(), "PROP3", "Box Three"),
      ),
    )

    webTestClient.get().uri("/property-containers/prison/LEI/box-locations")
      .headers(setAuthorisation(roles = listOf("ROLE_PRISONER_PROPERTY__RO")))
      .exchange()
      .expectStatus().isOk
      .expectBody()
      .jsonPath("$.totalElements").isEqualTo(3)
      .jsonPath("$.content.length()").isEqualTo(3)
      .jsonPath("$.content[0].name").isEqualTo("Box One")
      .jsonPath("$.content[0].containerCount").isEqualTo(0)
      .jsonPath("$.content[1].name").isEqualTo("Box Three")
      .jsonPath("$.content[1].containerCount").isEqualTo(0)
      .jsonPath("$.content[2].name").isEqualTo("Box Two")
      .jsonPath("$.content[2].containerCount").isEqualTo(1)
  }

  @Test
  fun `filters and paginates the prison's box locations by search query`() {
    hmppsAuth.stubGrantToken()
    locations.stubGetBoxLocations(
      "LEI",
      listOf(
        Triple(LOCATION_A.toString(), "PROP1", "Reception Store"),
        Triple(LOCATION_B.toString(), "PROP2", "Wing Store"),
        Triple(EMPTY_BOX.toString(), "PROP3", "Reserve Store"),
      ),
    )

    webTestClient.get().uri("/property-containers/prison/LEI/box-locations?query=re*store&size=1")
      .headers(setAuthorisation(roles = listOf("ROLE_PRISONER_PROPERTY__RO")))
      .exchange()
      .expectStatus().isOk
      .expectBody()
      // "re*store" matches "Reception Store" and "Reserve Store" (name), paged one at a time
      .jsonPath("$.totalElements").isEqualTo(2)
      .jsonPath("$.content.length()").isEqualTo(1)
      .jsonPath("$.content[0].name").isEqualTo("Reception Store")
  }

  @Test
  fun `returns the prison's box locations with most available spaces first when sorted`() {
    hmppsAuth.stubGrantToken()
    locations.stubGetBoxLocations(
      "LEI",
      listOf(
        Triple(LOCATION_B.toString(), "PROP2", "Box Two"),
        Triple(EMPTY_BOX.toString(), "PROP3", "Box Three"),
      ),
    )

    webTestClient.get().uri("/property-containers/prison/LEI/box-locations?sort=MOST_AVAILABLE")
      .headers(setAuthorisation(roles = listOf("ROLE_PRISONER_PROPERTY__RO")))
      .exchange()
      .expectStatus().isOk
      .expectBody()
      // both have capacity 10; Box Three is empty (10 spaces), Box Two holds the seeded container (9 spaces)
      .jsonPath("$.content[0].name").isEqualTo("Box Three")
      .jsonPath("$.content[0].availableSpaces").isEqualTo(10)
      .jsonPath("$.content[1].name").isEqualTo("Box Two")
      .jsonPath("$.content[1].availableSpaces").isEqualTo(9)
  }

  @Test
  fun `excludes storage locations that are full from the box locations`() {
    hmppsAuth.stubGrantToken()
    // Every location has capacity 1; LOCATION_B already holds the seeded container, so it is full and dropped.
    locations.stubGetBoxLocations(
      "LEI",
      listOf(
        Triple(LOCATION_B.toString(), "PROP2", "Full Box"),
        Triple(EMPTY_BOX.toString(), "PROP3", "Empty Box"),
      ),
      capacity = 1,
    )

    webTestClient.get().uri("/property-containers/prison/LEI/box-locations")
      .headers(setAuthorisation(roles = listOf("ROLE_PRISONER_PROPERTY__RO")))
      .exchange()
      .expectStatus().isOk
      .expectBody()
      .jsonPath("$.totalElements").isEqualTo(1)
      .jsonPath("$.content[0].name").isEqualTo("Empty Box")
      .jsonPath("$.content[0].availableSpaces").isEqualTo(1)
  }

  @Test
  fun `box locations returns forbidden without the read role`() {
    webTestClient.get().uri("/property-containers/prison/LEI/box-locations")
      .headers(setAuthorisation(roles = listOf("ROLE_WRONG")))
      .exchange()
      .expectStatus().isForbidden
  }

  @Test
  fun `box locations returns bad request for an invalid prison id`() {
    webTestClient.get().uri("/property-containers/prison/ZZZ/box-locations")
      .headers(setAuthorisation(roles = listOf("ROLE_PRISONER_PROPERTY__RO")))
      .exchange()
      .expectStatus().isBadRequest
  }

  @Test
  fun `describes the prisoner's movement status in the prison list - released`() {
    hmppsAuth.stubGrantToken()
    // the prisoner has been released (prisonId OUT, last movement REL) but their property remains at LEI
    prisonerSearch.stubFindByNumbersWithMovement(Triple("A1234BC", "OUT", "REL"))
    prisonRegister.stubGetPrisons()
    locations.stubPostLocationsBatch(LOCATION_B.toString())

    webTestClient.get().uri("/property-containers/prison/LEI")
      .headers(setAuthorisation(roles = listOf("ROLE_PRISONER_PROPERTY__RO")))
      .exchange()
      .expectStatus().isOk
      .expectBody()
      .jsonPath("$.content[0].prisonerMovementStatus").isEqualTo("RELEASED")
      .jsonPath("$.content[0].containers[0].prisonerMovementStatus").isEqualTo("RELEASED")
  }

  @Test
  fun `describes the prisoner's movement status in the prison list - in transit`() {
    hmppsAuth.stubGrantToken()
    prisonerSearch.stubFindByNumbersWithMovement(Triple("A1234BC", "TRN", "TRN"))
    prisonRegister.stubGetPrisons()
    locations.stubPostLocationsBatch(LOCATION_B.toString())

    webTestClient.get().uri("/property-containers/prison/LEI")
      .headers(setAuthorisation(roles = listOf("ROLE_PRISONER_PROPERTY__RO")))
      .exchange()
      .expectStatus().isOk
      .expectBody()
      .jsonPath("$.content[0].prisonerMovementStatus").isEqualTo("IN_TRANSIT")
  }

  @Test
  fun `filters the prison list by person location, resolved from prisoner-search`() {
    hmppsAuth.stubGrantToken()
    prisonRegister.stubGetPrisons()
    locations.stubPostLocationsBatch(LOCATION_B.toString())
    // the seeded A1234BC container is held at LEI, but the prisoner has moved on to MDI
    prisonerSearch.stubFindByNumbers("A1234BC" to "MDI")

    // "in this establishment" (LEI): the prisoner is now at MDI, so nothing matches
    webTestClient.get().uri("/property-containers/prison/LEI?personLocation=IN_ESTABLISHMENT")
      .headers(setAuthorisation(roles = listOf("ROLE_PRISONER_PROPERTY__RO")))
      .exchange()
      .expectStatus().isOk
      .expectBody()
      .jsonPath("$.totalElements").isEqualTo(0)

    // "no longer in this establishment": the property is still here but the person has left
    webTestClient.get().uri("/property-containers/prison/LEI?personLocation=LEFT_ESTABLISHMENT")
      .headers(setAuthorisation(roles = listOf("ROLE_PRISONER_PROPERTY__RO")))
      .exchange()
      .expectStatus().isOk
      .expectBody()
      .jsonPath("$.totalElements").isEqualTo(1)
      .jsonPath("$.content[0].prisonerNumber").isEqualTo("A1234BC")
  }

  @Test
  fun `omits due-for-transfer-in property by default but includes it when dueForTransferIn is set`() {
    hmppsAuth.stubGrantToken()
    prisonRegister.stubGetPrisons()
    locations.stubPostLocationsBatch()
    // B5678CD's container is held at LEI, but they were received at MDI, so it is due to transfer in to MDI.
    repository.save(dueForTransferInContainer("SEALIN", prisonerNumber = "B5678CD", heldAt = "LEI", receivedAt = "MDI"))
    prisonerSearch.stubFindByNumbers("B5678CD" to "MDI")
    prisonerSearch.stubFindByPrison("MDI", "B5678CD")

    // Viewing MDI by default: nothing is physically held at MDI, so the incoming property is not listed.
    webTestClient.get().uri("/property-containers/prison/MDI")
      .headers(setAuthorisation(roles = listOf("ROLE_PRISONER_PROPERTY__RO")))
      .exchange()
      .expectStatus().isOk
      .expectBody()
      .jsonPath("$.totalElements").isEqualTo(0)

    // With dueForTransferIn=true the incoming container surfaces, still recording its holding prison (LEI).
    webTestClient.get().uri("/property-containers/prison/MDI?dueForTransferIn=true")
      .headers(setAuthorisation(roles = listOf("ROLE_PRISONER_PROPERTY__RO")))
      .exchange()
      .expectStatus().isOk
      .expectBody()
      .jsonPath("$.totalElements").isEqualTo(1)
      .jsonPath("$.content[0].prisonerNumber").isEqualTo("B5678CD")
      .jsonPath("$.content[0].containers.length()").isEqualTo(1)
      .jsonPath("$.content[0].containers[0].currentSealNumber").isEqualTo("SEALIN")
      .jsonPath("$.content[0].containers[0].prisonId").isEqualTo("LEI")
      .jsonPath("$.content[0].containers[0].currentStatus").isEqualTo("DUE_FOR_TRANSFER_OUT")
  }

  @Test
  fun `dueForTransferIn alone returns only incoming property, not the viewed prison's held stock`() {
    hmppsAuth.stubGrantToken()
    prisonRegister.stubGetPrisons()
    locations.stubPostLocationsBatch(LOCATION_B.toString())
    // One container held at MDI (STORED), and one held at LEI due to transfer in to MDI.
    repository.save(dueForTransferInContainer("SEALIN", prisonerNumber = "B5678CD", heldAt = "LEI", receivedAt = "MDI"))
    repository.save(
      seedContainer().apply {
        prisonId = "MDI"
        refreshDerivedState()
      },
    )
    prisonerSearch.stubFindByNumbers("A1234BC" to "MDI", "B5678CD" to "MDI")
    // Both are at MDI, so both have property still sitting at LEI that is owed here.
    prisonerSearch.stubFindByPrison("MDI", "A1234BC", "B5678CD")

    // Ticking transfer-in on its own drops the held-here scope, so the container physically at MDI is not
    // listed - but both LEI containers are: B5678CD's, which records MDI as its destination, and A1234BC's
    // seeded one, which records nothing at all and is found purely because its owner is now here.
    webTestClient.get().uri("/property-containers/prison/MDI?dueForTransferIn=true")
      .headers(setAuthorisation(roles = listOf("ROLE_PRISONER_PROPERTY__RO")))
      .exchange()
      .expectStatus().isOk
      .expectBody()
      .jsonPath("$.totalElements").isEqualTo(2)
      .jsonPath("$.content[*].prisonerNumber").value<List<String>> { assertThat(it).containsExactly("A1234BC", "B5678CD") }
      .jsonPath("$.content[*].containers[*].prisonId").value<List<String>> { assertThat(it).containsOnly("LEI") }
  }

  /**
   * The reported gap: property left behind at another prison, with nothing on the container recording the
   * move, was invisible in the receiving prison's incoming list - even though the same container reads
   * "due for transfer out" at the holding prison and shows on the person's own property page.
   */
  @Test
  fun `dueForTransferIn surfaces property left at another prison for someone now here`() {
    hmppsAuth.stubGrantToken()
    prisonRegister.stubGetPrisons()
    locations.stubPostLocationsBatch()
    // Held at LEI with only a create event, so it records no destination of its own.
    repository.save(
      PropertyContainer(
        prisonerNumber = "B5678CD",
        prisonId = "LEI",
        containerType = ContainerType.STANDARD,
        createdByUserId = "USER1",
        currentSealNumber = "LEFTBEHIND",
      ).apply {
        events.add(PropertyEvent(this, PropertyEventType.CREATED_SEALED, baseTime, "USER1", sealNumber = "LEFTBEHIND", toPrisonId = "LEI"))
        refreshDerivedState()
      },
    )
    prisonerSearch.stubFindByNumbers("B5678CD" to "MDI")
    prisonerSearch.stubFindByPrison("MDI", "B5678CD")

    webTestClient.get().uri("/property-containers/prison/MDI?dueForTransferIn=true")
      .headers(setAuthorisation(roles = listOf("ROLE_PRISONER_PROPERTY__RO")))
      .exchange()
      .expectStatus().isOk
      .expectBody()
      .jsonPath("$.totalElements").isEqualTo(1)
      .jsonPath("$.content[0].prisonerNumber").isEqualTo("B5678CD")
      .jsonPath("$.content[0].containers[0].prisonId").isEqualTo("LEI")
      // Still reads as due for transfer out - the status is about the container, not about who is looking.
      .jsonPath("$.content[0].containers[0].currentStatus").isEqualTo("DUE_FOR_TRANSFER_OUT")
      // The destination falls back to where the owner actually is, so the row does not point nowhere.
      .jsonPath("$.content[0].containers[0].receivingPrisonId").isEqualTo("MDI")
  }

  /**
   * Leeds sends a box to Moorland, but the person is redirected to Isle of Wight. Before this, Leeds had closed
   * its record, Moorland listed a box that was never coming, and Isle of Wight - which actually has both the
   * person and the box - saw nothing at all.
   */
  @Test
  fun `a redirected transfer is incoming where the person actually went, and not where it was addressed`() {
    hmppsAuth.stubGrantToken()
    prisonRegister.stubGetPrisons()
    locations.stubPostLocationsBatch()
    repository.save(dueForTransferInContainer("SEALIN", prisonerNumber = "B5678CD", heldAt = "LEI", receivedAt = "MDI"))
    prisonerSearch.stubFindByNumbers("A1234BC" to "IWI", "B5678CD" to "IWI")
    prisonerSearch.stubFindByPrison("IWI", "B5678CD")
    prisonerSearch.stubFindByPrison("MDI")

    // Isle of Wight can now see it, so it can be logged in.
    webTestClient.get().uri("/property-containers/prison/IWI?dueForTransferIn=true")
      .headers(setAuthorisation(roles = listOf("ROLE_PRISONER_PROPERTY__RO")))
      .exchange()
      .expectStatus().isOk
      .expectBody()
      .jsonPath("$.totalElements").isEqualTo(1)
      .jsonPath("$.content[0].prisonerNumber").isEqualTo("B5678CD")
      .jsonPath("$.content[0].containers[0].currentSealNumber").isEqualTo("SEALIN")

    // Moorland no longer lists a box that is not coming - nothing would ever have arrived to clear it.
    webTestClient.get().uri("/property-containers/prison/MDI?dueForTransferIn=true")
      .headers(setAuthorisation(roles = listOf("ROLE_PRISONER_PROPERTY__RO")))
      .exchange()
      .expectStatus().isOk
      .expectBody()
      .jsonPath("$.totalElements").isEqualTo(0)
  }

  @Test
  fun `a box already sent to one prison is incoming where its owner actually went`() {
    hmppsAuth.stubGrantToken()
    prisonRegister.stubGetPrisons()
    locations.stubPostLocationsBatch()
    // Leeds has marked it transferred out to Moorland, so Leeds has closed its record - but the person is at
    // Isle of Wight, which had no way of knowing the box existed.
    repository.save(
      PropertyContainer(
        prisonerNumber = "B5678CD",
        prisonId = "LEI",
        containerType = ContainerType.STANDARD,
        createdByUserId = "USER1",
        currentSealNumber = "SENTAWAY",
      ).apply {
        events.add(PropertyEvent(this, PropertyEventType.CREATED_SEALED, baseTime, "USER1", sealNumber = "SENTAWAY", toPrisonId = "LEI"))
        events.add(PropertyEvent(this, PropertyEventType.TRANSFERRED, baseTime.plusDays(1), "USER1", fromPrisonId = "LEI", toPrisonId = "MDI"))
        removalOutcome = uk.gov.justice.digital.hmpps.prisonerpropertyapi.domain.RemovalOutcome.TRANSFERRED
        removalDate = baseTime.toLocalDate()
        refreshDerivedState()
      },
    )
    prisonerSearch.stubFindByNumbers("A1234BC" to "IWI", "B5678CD" to "IWI")
    prisonerSearch.stubFindByPrison("IWI", "B5678CD")
    prisonerSearch.stubFindByPrison("MDI")

    webTestClient.get().uri("/property-containers/prison/IWI?dueForTransferIn=true")
      .headers(setAuthorisation(roles = listOf("ROLE_PRISONER_PROPERTY__RO")))
      .exchange()
      .expectStatus().isOk
      .expectBody()
      .jsonPath("$.totalElements").isEqualTo(1)
      .jsonPath("$.content[0].containers[0].currentSealNumber").isEqualTo("SENTAWAY")

    webTestClient.get().uri("/property-containers/prison/MDI?dueForTransferIn=true")
      .headers(setAuthorisation(roles = listOf("ROLE_PRISONER_PROPERTY__RO")))
      .exchange()
      .expectStatus().isOk
      .expectBody()
      .jsonPath("$.totalElements").isEqualTo(0)
  }

  @Test
  fun `a transfer sent ahead of someone still in transit stays listed at the prison it was addressed to`() {
    hmppsAuth.stubGrantToken()
    prisonRegister.stubGetPrisons()
    locations.stubPostLocationsBatch()
    repository.save(dueForTransferInContainer("SEALIN", prisonerNumber = "B5678CD", heldAt = "LEI", receivedAt = "MDI"))
    // Nobody can say where the box should go until they arrive somewhere, so the sender's intention stands.
    prisonerSearch.stubFindByNumbersWithMovement(Triple("A1234BC", "TRN", "TRN"), Triple("B5678CD", "TRN", "TRN"))
    prisonerSearch.stubFindByPrison("MDI")

    webTestClient.get().uri("/property-containers/prison/MDI?dueForTransferIn=true")
      .headers(setAuthorisation(roles = listOf("ROLE_PRISONER_PROPERTY__RO")))
      .exchange()
      .expectStatus().isOk
      .expectBody()
      .jsonPath("$.totalElements").isEqualTo(1)
      .jsonPath("$.content[0].containers[0].currentSealNumber").isEqualTo("SEALIN")
  }

  @Test
  fun `dueForTransferIn falls back to recorded destinations when the prison roll cannot be resolved`() {
    hmppsAuth.stubGrantToken()
    prisonRegister.stubGetPrisons()
    locations.stubPostLocationsBatch()
    repository.save(dueForTransferInContainer("SEALIN", prisonerNumber = "B5678CD", heldAt = "LEI", receivedAt = "MDI"))
    // A1234BC's seeded container at LEI records no destination, so only the roll could have found it.
    prisonerSearch.stubFindByNumbers("A1234BC" to "MDI", "B5678CD" to "MDI")
    prisonerSearch.stubFindByPrisonFails("MDI")

    webTestClient.get().uri("/property-containers/prison/MDI?dueForTransferIn=true")
      .headers(setAuthorisation(roles = listOf("ROLE_PRISONER_PROPERTY__RO")))
      .exchange()
      .expectStatus().isOk
      .expectBody()
      // The list narrows to what the containers themselves record rather than the read failing.
      .jsonPath("$.totalElements").isEqualTo(1)
      .jsonPath("$.content[0].prisonerNumber").isEqualTo("B5678CD")
  }

  @Test
  fun `the holding prison still lists incoming property as due for transfer out`() {
    hmppsAuth.stubGrantToken()
    prisonRegister.stubGetPrisons()
    locations.stubPostLocationsBatch()
    repository.save(dueForTransferInContainer("SEALIN", prisonerNumber = "B5678CD", heldAt = "LEI", receivedAt = "MDI"))
    prisonerSearch.stubFindByNumbers("A1234BC" to "MDI", "B5678CD" to "MDI")

    // From LEI (the holding prison) the same container is held here and reads as due for transfer out. So does
    // the container seeded in setUp, whose owner is also at MDI - a container flagged by an event and one
    // flagged only by its owner having moved are indistinguishable to the filter, as they must be.
    webTestClient.get().uri("/property-containers/prison/LEI?status=DUE_FOR_TRANSFER_OUT")
      .headers(setAuthorisation(roles = listOf("ROLE_PRISONER_PROPERTY__RO")))
      .exchange()
      .expectStatus().isOk
      .expectBody()
      .jsonPath("$.totalElements").isEqualTo(2)
      .jsonPath("$.content[*].prisonerNumber").value<List<String>> { assertThat(it).containsExactly("A1234BC", "B5678CD") }
      .jsonPath("$.content[*].containers[*].currentStatus")
      .value<List<String>> { assertThat(it).containsOnly("DUE_FOR_TRANSFER_OUT") }
  }

  @Test
  fun `returns the prison property summary counts`() {
    hmppsAuth.stubGrantToken()
    // setUp already seeded one STORED container at LEI; add one due for disposal and one due to transfer out
    repository.save(containerWithStatus("SEALD") { proposedDisposalDate = baseTime.toLocalDate() })
    repository.save(
      containerWithStatus("SEALT") {
        events.add(PropertyEvent(this, PropertyEventType.PRISONER_RECEIVED, baseTime.plusHours(1), "USER1"))
      },
    )
    locations.stubGetBoxLocations(
      "LEI",
      listOf(
        Triple(LOCATION_A.toString(), "PROP1", "Box One"),
        Triple(LOCATION_B.toString(), "PROP2", "Box Two"),
        Triple(EMPTY_BOX.toString(), "PROP3", "Box Three"),
      ),
      capacity = 1,
    )
    // The owner has moved to Moorland, so all three of their containers here are due to follow them - except
    // the one whose disposal date has arisen, which disposal claims instead.
    prisonerSearch.stubFindByNumbers("A1234BC" to "MDI")

    webTestClient.get().uri("/property-containers/prison/LEI/summary")
      .headers(setAuthorisation(roles = listOf("ROLE_PRISONER_PROPERTY__RO")))
      .exchange()
      .expectStatus().isOk
      .expectBody()
      // Each of the 3 boxes has capacity 1; LOCATION_B holds the one seeded container (0 spaces), the other
      // two are empty (1 space each), so 2 spaces remain across the prison.
      .jsonPath("$.availableStorageSpaces").isEqualTo(2)
      .jsonPath("$.storedOnSite").isEqualTo(1)
      // The seeded container and SEALT. SEALD is *not* here: a container due for disposal is counted once, in
      // dueToBeDisposed only - it used to be counted in both.
      .jsonPath("$.dueToTransferOut").isEqualTo(2)
      // SEALD's proposed disposal date (2026-01-01) has arisen.
      .jsonPath("$.dueToBeDisposed").isEqualTo(1)
      .jsonPath("$.dueToBeReturned").isEqualTo(0)
  }

  @Test
  fun `summary counts fall back to the persisted statuses when prisoner-search is unavailable`() {
    hmppsAuth.stubGrantToken()
    repository.save(
      containerWithStatus("SEALT") {
        events.add(PropertyEvent(this, PropertyEventType.PRISONER_RECEIVED, baseTime.plusHours(1), "USER1"))
      },
    )
    locations.stubGetBoxLocations("LEI", listOf(Triple(LOCATION_B.toString(), "PROP2", "Box Two")), capacity = 5)
    // No bulk stub: the lookup fails and degrades to no prisoners, so nothing can be reclassified.
    prisonerSearch.stubFindByNumbersFails()

    webTestClient.get().uri("/property-containers/prison/LEI/summary")
      .headers(setAuthorisation(roles = listOf("ROLE_PRISONER_PROPERTY__RO")))
      .exchange()
      .expectStatus().isOk
      .expectBody()
      // The status the container itself records, i.e. the behaviour before any of this existed - and the rows
      // and filter degrade the same way, so the page stays self-consistent.
      .jsonPath("$.dueToTransferOut").isEqualTo(1)
      .jsonPath("$.dueToBeReturned").isEqualTo(0)
  }

  @Test
  fun `summary returns forbidden without the read role`() {
    webTestClient.get().uri("/property-containers/prison/LEI/summary")
      .headers(setAuthorisation(roles = listOf("ROLE_WRONG")))
      .exchange()
      .expectStatus().isForbidden
  }

  @Test
  fun `summary returns bad request for an invalid prison id`() {
    webTestClient.get().uri("/property-containers/prison/ZZZ/summary")
      .headers(setAuthorisation(roles = listOf("ROLE_PRISONER_PROPERTY__RO")))
      .exchange()
      .expectStatus().isBadRequest
  }

  @Test
  fun `prisoner summary at the prisoner's own prison counts property here and at other prisons`() {
    hmppsAuth.stubGrantToken()
    // The prisoner is currently at Leeds; setUp already seeded one STORED container held there.
    prisonerSearch.stubGetPrisoner("A1234BC", prisonId = "LEI")
    prisonRegister.stubGetPrisons()
    // Held elsewhere (MDI) and due to transfer in to Leeds.
    repository.save(dueForTransferInContainer("SEALIN", prisonerNumber = "A1234BC", heldAt = "MDI", receivedAt = "LEI"))
    // Already sent from MDI to Leeds and not yet logged on arrival: removed at MDI, but still incoming here.
    repository.save(
      containerWithStatus("SEALTRN", prisonId = "MDI") {
        events.add(PropertyEvent(this, PropertyEventType.TRANSFERRED, baseTime.plusHours(1), "USER2", fromPrisonId = "MDI", toPrisonId = "LEI"))
        removalOutcome = RemovalOutcome.TRANSFERRED
        removalDate = baseTime.toLocalDate()
      },
    )
    // Flagged due for transfer out on its own record, but the owner is here, so it reads stored - as it does on
    // the prisoner's property page.
    repository.save(
      containerWithStatus("SEALT") {
        events.add(PropertyEvent(this, PropertyEventType.PRISONER_RECEIVED, baseTime.plusHours(1), "USER1"))
      },
    )
    // Held at Leeds and due for return following release.
    repository.save(
      containerWithStatus("SEALR") {
        events.add(PropertyEvent(this, PropertyEventType.PRISONER_RELEASED, baseTime.plusHours(1), "USER1"))
      },
    )
    // Held at Leeds with a disposal date that has already arisen.
    repository.save(containerWithStatus("SEALD") { proposedDisposalDate = baseTime.toLocalDate() })
    // A removed container - excluded from the active counts but proving the prisoner has had property.
    repository.save(
      containerWithStatus("SEALX") {
        removalOutcome = RemovalOutcome.DISPOSED
        removalDate = baseTime.toLocalDate()
      },
    )

    webTestClient.get().uri("/property-containers/prisoner/A1234BC/summary?prisonId=LEI")
      .headers(setAuthorisation(roles = listOf("ROLE_PRISONER_PROPERTY__RO")))
      .exchange()
      .expectStatus().isOk
      .expectBody()
      .jsonPath("$.prisonId").isEqualTo("LEI")
      .jsonPath("$.prisonName").isEqualTo("Leeds (HMP)")
      .jsonPath("$.prisonerHeldHere").isEqualTo(true)
      .jsonPath("$.currentEstablishmentId").isEqualTo("LEI")
      .jsonPath("$.currentEstablishmentName").isEqualTo("Leeds (HMP)")
      // Held at Leeds and active: the seed, the flagged one, the return and the disposal one.
      .jsonPath("$.heldAtThisPrison").isEqualTo(4)
      .jsonPath("$.dueToTransferOut").isEqualTo(0)
      .jsonPath("$.dueToBeReturned").isEqualTo(1)
      .jsonPath("$.dueToBeDisposed").isEqualTo(1)
      // Only the incoming container is still held elsewhere; the one already sent is also on its way.
      .jsonPath("$.heldAtOtherPrisons").isEqualTo(1)
      .jsonPath("$.dueToTransferIn").isEqualTo(2)
      // Property elsewhere that is coming here is counted as incoming only.
      .jsonPath("$.dueToBeReturnedAtOtherPrisons").isEqualTo(0)
      .jsonPath("$.dueToBeDisposedAtOtherPrisons").isEqualTo(0)
      .jsonPath("$.hasEverHadProperty").isEqualTo(true)
  }

  /**
   * Found on a dev prisoner viewed from Leeds: property held at another prison read "Due for return" on the
   * prisoner's property page, under "Property due to be transferred in", but the summary only had it in
   * heldAtOtherPrisons, so the profile card could not say so. It is not coming here, so it must not be counted
   * as due to transfer in either.
   */
  @Test
  fun `prisoner summary at the prisoner's own prison counts property elsewhere that is due for return or disposal`() {
    hmppsAuth.stubGrantToken()
    // Held at Leeds and released tomorrow, so property anywhere reads due for return.
    prisonerSearch.stubGetPrisoner("A1234BC", prisonId = "LEI", confirmedReleaseDate = LocalDate.now().plusDays(1).toString())
    prisonRegister.stubGetPrisons()
    repository.save(containerWithStatus("SEALMR", prisonId = "MDI") {})
    repository.save(containerWithStatus("SEALMD", prisonId = "MDI") { proposedDisposalDate = baseTime.toLocalDate() })

    webTestClient.get().uri("/property-containers/prisoner/A1234BC/summary?prisonId=LEI")
      .headers(setAuthorisation(roles = listOf("ROLE_PRISONER_PROPERTY__RO")))
      .exchange()
      .expectStatus().isOk
      .expectBody()
      .jsonPath("$.prisonerHeldHere").isEqualTo(true)
      // The seeded Leeds container.
      .jsonPath("$.heldAtThisPrison").isEqualTo(1)
      .jsonPath("$.dueToBeReturned").isEqualTo(1)
      .jsonPath("$.heldAtOtherPrisons").isEqualTo(2)
      .jsonPath("$.dueToTransferIn").isEqualTo(0)
      .jsonPath("$.dueToBeReturnedAtOtherPrisons").isEqualTo(1)
      .jsonPath("$.dueToBeDisposedAtOtherPrisons").isEqualTo(1)

    // Moorland, where the prisoner is not held: the same two containers are its own to return and dispose of.
    webTestClient.get().uri("/property-containers/prisoner/A1234BC/summary?prisonId=MDI")
      .headers(setAuthorisation(roles = listOf("ROLE_PRISONER_PROPERTY__RO")))
      .exchange()
      .expectStatus().isOk
      .expectBody()
      .jsonPath("$.prisonerHeldHere").isEqualTo(false)
      .jsonPath("$.heldAtThisPrison").isEqualTo(2)
      .jsonPath("$.dueToBeReturned").isEqualTo(1)
      .jsonPath("$.dueToBeDisposed").isEqualTo(1)
      .jsonPath("$.heldAtOtherPrisons").isEqualTo(0)
      .jsonPath("$.dueToBeReturnedAtOtherPrisons").isEqualTo(0)
      .jsonPath("$.dueToBeDisposedAtOtherPrisons").isEqualTo(0)
  }

  @Test
  fun `prisoner summary reads differently at the prison holding the property and at the prisoner's prison`() {
    hmppsAuth.stubGrantToken()
    // The prisoner is at Moorland; setUp seeded a container still held at Leeds.
    prisonerSearch.stubGetPrisoner("A1234BC", prisonId = "MDI")
    prisonRegister.stubGetPrisons()
    repository.save(containerWithStatus("SEALM", prisonId = "MDI") {})

    // Leeds, found through global search: only what Leeds holds, which has to follow them to Moorland.
    webTestClient.get().uri("/property-containers/prisoner/A1234BC/summary?prisonId=LEI")
      .headers(setAuthorisation(roles = listOf("ROLE_PRISONER_PROPERTY__RO")))
      .exchange()
      .expectStatus().isOk
      .expectBody()
      .jsonPath("$.prisonId").isEqualTo("LEI")
      .jsonPath("$.prisonerHeldHere").isEqualTo(false)
      .jsonPath("$.currentEstablishmentId").isEqualTo("MDI")
      .jsonPath("$.heldAtThisPrison").isEqualTo(1)
      .jsonPath("$.dueToTransferOut").isEqualTo(1)
      .jsonPath("$.heldAtOtherPrisons").isEqualTo(0)
      .jsonPath("$.dueToTransferIn").isEqualTo(0)

    // Moorland: their own property here, plus the Leeds container due to come in.
    webTestClient.get().uri("/property-containers/prisoner/A1234BC/summary?prisonId=MDI")
      .headers(setAuthorisation(roles = listOf("ROLE_PRISONER_PROPERTY__RO")))
      .exchange()
      .expectStatus().isOk
      .expectBody()
      .jsonPath("$.prisonId").isEqualTo("MDI")
      .jsonPath("$.prisonName").isEqualTo("Moorland (HMP & YOI)")
      .jsonPath("$.prisonerHeldHere").isEqualTo(true)
      .jsonPath("$.heldAtThisPrison").isEqualTo(1)
      .jsonPath("$.dueToTransferOut").isEqualTo(0)
      .jsonPath("$.heldAtOtherPrisons").isEqualTo(1)
      .jsonPath("$.dueToTransferIn").isEqualTo(1)
  }

  @Test
  fun `prisoner summary counts property left at the viewing prison as due to transfer out while the prisoner is in transit`() {
    hmppsAuth.stubGrantToken()
    prisonerSearch.stubGetPrisoner("A1234BC", prisonId = "TRN", lastMovementTypeCode = "TRN")
    prisonRegister.stubGetPrisons()

    webTestClient.get().uri("/property-containers/prisoner/A1234BC/summary?prisonId=LEI")
      .headers(setAuthorisation(roles = listOf("ROLE_PRISONER_PROPERTY__RO")))
      .exchange()
      .expectStatus().isOk
      .expectBody()
      .jsonPath("$.prisonerHeldHere").isEqualTo(false)
      .jsonPath("$.currentEstablishmentId").doesNotExist()
      .jsonPath("$.currentEstablishmentName").doesNotExist()
      .jsonPath("$.heldAtThisPrison").isEqualTo(1)
      .jsonPath("$.dueToTransferOut").isEqualTo(1)
      .jsonPath("$.dueToBeReturned").isEqualTo(0)
  }

  @Test
  fun `prisoner summary for a released prisoner counts only property the viewing prison still holds`() {
    hmppsAuth.stubGrantToken()
    prisonerSearch.stubGetPrisoner("A1234BC", prisonId = "OUT", lastMovementTypeCode = "REL")
    prisonRegister.stubGetPrisons()

    // Leeds still holds the seeded container, which is due back to them.
    webTestClient.get().uri("/property-containers/prisoner/A1234BC/summary?prisonId=LEI")
      .headers(setAuthorisation(roles = listOf("ROLE_PRISONER_PROPERTY__RO")))
      .exchange()
      .expectStatus().isOk
      .expectBody()
      .jsonPath("$.prisonerHeldHere").isEqualTo(false)
      .jsonPath("$.currentEstablishmentId").doesNotExist()
      .jsonPath("$.heldAtThisPrison").isEqualTo(1)
      .jsonPath("$.dueToBeReturned").isEqualTo(1)
      .jsonPath("$.dueToTransferOut").isEqualTo(0)

    // Moorland holds nothing for them, so there is nothing to show there.
    webTestClient.get().uri("/property-containers/prisoner/A1234BC/summary?prisonId=MDI")
      .headers(setAuthorisation(roles = listOf("ROLE_PRISONER_PROPERTY__RO")))
      .exchange()
      .expectStatus().isOk
      .expectBody()
      .jsonPath("$.prisonerHeldHere").isEqualTo(false)
      .jsonPath("$.heldAtThisPrison").isEqualTo(0)
      .jsonPath("$.dueToBeReturned").isEqualTo(0)
      .jsonPath("$.heldAtOtherPrisons").isEqualTo(0)
      .jsonPath("$.hasEverHadProperty").isEqualTo(true)
  }

  @Test
  fun `prisoner summary reports no property when the prisoner has none`() {
    hmppsAuth.stubGrantToken()
    prisonerSearch.stubGetPrisoner("B5678CD")
    prisonRegister.stubGetPrisons()

    webTestClient.get().uri("/property-containers/prisoner/B5678CD/summary?prisonId=MDI")
      .headers(setAuthorisation(roles = listOf("ROLE_PRISONER_PROPERTY__RO")))
      .exchange()
      .expectStatus().isOk
      .expectBody()
      .jsonPath("$.prisonerHeldHere").isEqualTo(true)
      .jsonPath("$.currentEstablishmentId").isEqualTo("MDI")
      .jsonPath("$.currentEstablishmentName").isEqualTo("Moorland (HMP & YOI)")
      .jsonPath("$.heldAtThisPrison").isEqualTo(0)
      .jsonPath("$.dueToTransferOut").isEqualTo(0)
      .jsonPath("$.dueToBeReturned").isEqualTo(0)
      .jsonPath("$.dueToBeDisposed").isEqualTo(0)
      .jsonPath("$.heldAtOtherPrisons").isEqualTo(0)
      .jsonPath("$.dueToTransferIn").isEqualTo(0)
      .jsonPath("$.dueToBeReturnedAtOtherPrisons").isEqualTo(0)
      .jsonPath("$.dueToBeDisposedAtOtherPrisons").isEqualTo(0)
      .jsonPath("$.hasEverHadProperty").isEqualTo(false)
  }

  @Test
  fun `prisoner summary returns forbidden without the read role`() {
    webTestClient.get().uri("/property-containers/prisoner/A1234BC/summary?prisonId=LEI")
      .headers(setAuthorisation(roles = listOf("ROLE_WRONG")))
      .exchange()
      .expectStatus().isForbidden
  }

  @Test
  fun `prisoner summary returns bad request for an invalid prisoner number`() {
    webTestClient.get().uri("/property-containers/prisoner/NOTVALID/summary?prisonId=LEI")
      .headers(setAuthorisation(roles = listOf("ROLE_PRISONER_PROPERTY__RO")))
      .exchange()
      .expectStatus().isBadRequest
  }

  @Test
  fun `prisoner summary returns bad request without the viewing prison`() {
    webTestClient.get().uri("/property-containers/prisoner/A1234BC/summary")
      .headers(setAuthorisation(roles = listOf("ROLE_PRISONER_PROPERTY__RO")))
      .exchange()
      .expectStatus().isBadRequest
  }

  @Test
  fun `prisoner summary returns bad request for an invalid viewing prison`() {
    webTestClient.get().uri("/property-containers/prisoner/A1234BC/summary?prisonId=ZZZ")
      .headers(setAuthorisation(roles = listOf("ROLE_PRISONER_PROPERTY__RO")))
      .exchange()
      .expectStatus().isBadRequest
  }

  private fun containerWithStatus(seal: String, prisonId: String = "LEI", configure: PropertyContainer.() -> Unit): PropertyContainer {
    val container = PropertyContainer(
      prisonerNumber = "A1234BC",
      prisonId = prisonId,
      containerType = ContainerType.STANDARD,
      createdByUserId = "USER1",
      currentSealNumber = seal,
    )
    container.events.add(
      PropertyEvent(container, PropertyEventType.CREATED_SEALED, baseTime, "USER1", sealNumber = seal),
    )
    container.configure()
    container.refreshDerivedState()
    return container
  }

  /**
   * A container physically held at [heldAt] whose owner was received at [receivedAt], so it is due for
   * transfer out from [heldAt] and, equivalently, due to be transferred *in* to [receivedAt]
   * (receivingPrisonId = receivedAt).
   */
  private fun dueForTransferInContainer(seal: String, prisonerNumber: String, heldAt: String, receivedAt: String): PropertyContainer {
    val container = PropertyContainer(
      prisonerNumber = prisonerNumber,
      prisonId = heldAt,
      containerType = ContainerType.STANDARD,
      createdByUserId = "USER1",
      currentSealNumber = seal,
    )
    container.events.add(
      PropertyEvent(container, PropertyEventType.CREATED_SEALED, baseTime, "USER1", sealNumber = seal, toPrisonId = heldAt),
    )
    container.events.add(
      PropertyEvent(container, PropertyEventType.PRISONER_RECEIVED, baseTime.plusHours(1), "PRISONER_PROPERTY_API", fromPrisonId = heldAt, toPrisonId = receivedAt),
    )
    container.refreshDerivedState()
    return container
  }

  private fun seedContainer(): PropertyContainer {
    val container = PropertyContainer(
      prisonerNumber = "A1234BC",
      prisonId = "LEI",
      containerType = ContainerType.STANDARD,
      createdByUserId = "USER1",
      currentSealNumber = "SEAL002",
    )
    container.events.add(
      PropertyEvent(container, PropertyEventType.CREATED_SEALED, baseTime, "USER1", sealNumber = "SEAL001", toInternalLocationId = LOCATION_A),
    )
    container.events.add(
      PropertyEvent(container, PropertyEventType.SEAL_CHANGED, baseTime.plusHours(1), "USER1", sealNumber = "SEAL002"),
    )
    container.events.add(
      PropertyEvent(container, PropertyEventType.MOVED, baseTime.plusHours(2), "USER1", toInternalLocationId = LOCATION_B),
    )
    container.refreshDerivedState()
    return container
  }

  /**
   * A container created as STANDARD and later changed to EXCESS without moving, so its events disagree with
   * its current type. Reproduces the reported defect: the history must show STANDARD on the creation and
   * EXCESS only from the change onwards, rather than EXCESS throughout.
   */
  private fun retypedContainer(): PropertyContainer {
    val container = PropertyContainer(
      prisonerNumber = "A1234BC",
      prisonId = "LEI",
      containerType = ContainerType.EXCESS,
      createdByUserId = "USER1",
      currentSealNumber = "SEAL010",
    )
    container.events.add(
      PropertyEvent(
        container,
        PropertyEventType.CREATED_SEALED,
        baseTime,
        "USER1",
        sealNumber = "SEAL010",
        toInternalLocationId = LOCATION_A,
        containerType = ContainerType.STANDARD,
      ),
    )
    container.events.add(
      PropertyEvent(container, PropertyEventType.CONTAINER_TYPE_CHANGE, baseTime.plusHours(1), "USER1"),
    )
    container.refreshDerivedState()
    return container
  }

  /**
   * A second container for A1234BC transferred out via the remove endpoint (two-record model): created and
   * sealed at Leeds, flagged due for transfer out when the prisoner was received at Moorland, then removed as
   * TRANSFERRED to Moorland - its prisonId stays Leeds (the sending prison) and it is not yet reconciled.
   * Later-dated than [seedContainer] so its events sort to the top of the timeline.
   */
  private fun transferredContainer(): PropertyContainer {
    val container = PropertyContainer(
      prisonerNumber = "A1234BC",
      prisonId = "LEI",
      containerType = ContainerType.VALUABLES,
      createdByUserId = "USER1",
      currentSealNumber = "SN880032",
    )
    container.events.add(
      PropertyEvent(container, PropertyEventType.CREATED_SEALED, baseTime.plusDays(1), "USER1", sealNumber = "SN880032", toPrisonId = "LEI"),
    )
    container.events.add(
      PropertyEvent(container, PropertyEventType.PRISONER_RECEIVED, baseTime.plusDays(2), "PRISONER_PROPERTY_API", fromPrisonId = "LEI", toPrisonId = "MDI"),
    )
    container.events.add(
      PropertyEvent(container, PropertyEventType.TRANSFERRED, baseTime.plusDays(3), "USER2", eventDate = baseTime.plusDays(3).toLocalDate(), fromPrisonId = "LEI", toPrisonId = "MDI"),
    )
    container.removalOutcome = RemovalOutcome.TRANSFERRED
    container.removalDate = baseTime.plusDays(3).toLocalDate()
    container.refreshDerivedState()
    return container
  }

  private companion object {
    private val baseTime: LocalDateTime = LocalDateTime.parse("2026-01-01T09:00:00")
    private val LOCATION_A: UUID = UUID.fromString("11111111-1111-1111-1111-111111111111")
    private val LOCATION_B: UUID = UUID.fromString("22222222-2222-2222-2222-222222222222")
    private val EMPTY_BOX: UUID = UUID.fromString("33333333-3333-3333-3333-333333333333")
  }
}
