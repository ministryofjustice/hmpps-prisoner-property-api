package uk.gov.justice.digital.hmpps.prisonerpropertyapi.service

import org.assertj.core.api.Assertions.assertThat
import org.assertj.core.api.Assertions.assertThatThrownBy
import org.junit.jupiter.api.BeforeEach
import org.junit.jupiter.api.Test
import org.mockito.kotlin.any
import org.mockito.kotlin.check
import org.mockito.kotlin.eq
import org.mockito.kotlin.mock
import org.mockito.kotlin.never
import org.mockito.kotlin.times
import org.mockito.kotlin.verify
import org.mockito.kotlin.whenever
import org.springframework.data.domain.PageImpl
import org.springframework.data.domain.PageRequest
import org.springframework.data.domain.Pageable
import org.springframework.data.domain.Sort
import uk.gov.justice.digital.hmpps.prisonerpropertyapi.client.LocationDetail
import uk.gov.justice.digital.hmpps.prisonerpropertyapi.client.LocationsClient
import uk.gov.justice.digital.hmpps.prisonerpropertyapi.client.PersonLocationClient
import uk.gov.justice.digital.hmpps.prisonerpropertyapi.client.PrisonRegisterClient
import uk.gov.justice.digital.hmpps.prisonerpropertyapi.client.PrisonRoll
import uk.gov.justice.digital.hmpps.prisonerpropertyapi.client.Prisoner
import uk.gov.justice.digital.hmpps.prisonerpropertyapi.client.PrisonerSearchClient
import uk.gov.justice.digital.hmpps.prisonerpropertyapi.client.PropertyLocation
import uk.gov.justice.digital.hmpps.prisonerpropertyapi.domain.ContainerStatus
import uk.gov.justice.digital.hmpps.prisonerpropertyapi.domain.ContainerType
import uk.gov.justice.digital.hmpps.prisonerpropertyapi.domain.LocationContainerCount
import uk.gov.justice.digital.hmpps.prisonerpropertyapi.domain.PersonLocation
import uk.gov.justice.digital.hmpps.prisonerpropertyapi.domain.PrisonPropertyFilter
import uk.gov.justice.digital.hmpps.prisonerpropertyapi.domain.PrisonerMovementStatus
import uk.gov.justice.digital.hmpps.prisonerpropertyapi.domain.PrisonerStatusContainerCount
import uk.gov.justice.digital.hmpps.prisonerpropertyapi.domain.PropertyContainer
import uk.gov.justice.digital.hmpps.prisonerpropertyapi.domain.PropertyContainerRepository
import uk.gov.justice.digital.hmpps.prisonerpropertyapi.domain.PropertyEvent
import uk.gov.justice.digital.hmpps.prisonerpropertyapi.domain.PropertyEventType
import uk.gov.justice.digital.hmpps.prisonerpropertyapi.domain.RemovalOutcome
import uk.gov.justice.digital.hmpps.prisonerpropertyapi.dto.PrisonPropertySummaryDto
import java.time.LocalDate
import java.time.LocalDateTime
import java.util.Optional
import java.util.UUID

class PropertyContainerServiceTest {

  private val repository = mock<PropertyContainerRepository>()
  private val prisonerSearchClient = mock<PrisonerSearchClient>()
  private val prisonRegisterClient = mock<PrisonRegisterClient>()
  private val locationsClient = mock<LocationsClient>()
  private val personLocationClient = mock<PersonLocationClient>()
  private val activeAgenciesService = mock<ActiveAgenciesService>()

  // The resolver and overlay factory are the real thing, not mocks: they hold the status rule under test, and
  // stubbing them would let the rows, counts and filter drift apart again - which is the bug being fixed.
  private val statusResolver = ContainerStatusResolver()
  private val overlayFactory = PrisonStatusOverlayFactory(prisonerSearchClient, statusResolver)
  private val prisonRollFactory = PrisonRollFactory(prisonerSearchClient)
  private val service = PropertyContainerService(
    repository,
    prisonerSearchClient,
    prisonRegisterClient,
    locationsClient,
    personLocationClient,
    activeAgenciesService,
    statusResolver,
    overlayFactory,
    prisonRollFactory,
  )

  @BeforeEach
  fun stubEnrichmentByDefault() {
    whenever(prisonerSearchClient.getPrisoner("A1234BC")).thenReturn(prisoner(prisonId = "LEI"))
    whenever(prisonRegisterClient.getPrisonNames()).thenReturn(mapOf("LEI" to "Leeds (HMP)", "MDI" to "Moorland (HMP)"))
    whenever(locationsClient.getLocations(any())).thenReturn(
      mapOf(LOCATION_B to LocationDetail(id = LOCATION_B, prisonId = "LEI", code = "PROP", pathHierarchy = "RECP-PROP", localName = "Reception Property Store")),
    )
  }

  @Test
  fun `getByPrisonerNumber maps containers to enriched DTOs with derived and resolved fields`() {
    whenever(repository.findByPrisonerNumber("A1234BC")).thenReturn(listOf(containerWithHistory()))

    val result = service.getByPrisonerNumber("A1234BC")

    assertThat(result).singleElement().satisfies({
      assertThat(it.prisonerNumber).isEqualTo("A1234BC")
      assertThat(it.prisonerName).isEqualTo("John Smith")
      assertThat(it.prisonName).isEqualTo("Leeds (HMP)")
      assertThat(it.prisonerCurrentPrisonId).isEqualTo("LEI")
      assertThat(it.prisonerCurrentPrisonName).isEqualTo("Leeds (HMP)")
      assertThat(it.prisonerMovementStatus).isEqualTo(PrisonerMovementStatus.IN_ESTABLISHMENT)
      assertThat(it.inPrisonersCurrentPrison).isTrue()
      assertThat(it.currentSealNumber).isEqualTo("SEAL002")
      assertThat(it.currentStatus).isEqualTo(ContainerStatus.STORED)
      assertThat(it.currentLocation).isEqualTo(LOCATION_B)
      assertThat(it.locationDescription).isEqualTo("Reception Property Store")
    })
    verify(repository).findByPrisonerNumber("A1234BC")
  }

  @Test
  fun `getByPrisonerNumber returns an empty list without calling enrichment when the prisoner has no containers`() {
    whenever(repository.findByPrisonerNumber("A1234BC")).thenReturn(emptyList())

    assertThat(service.getByPrisonerNumber("A1234BC")).isEmpty()
    verify(prisonerSearchClient, never()).getPrisoner(any())
  }

  @Test
  fun `getByPrisonerNumber filters to the requested statuses`() {
    val stored = containerAt("LEI", "SEALA")
    val disposed = containerAt("LEI", "SEALB").apply {
      removalOutcome = RemovalOutcome.DISPOSED
      removalDate = LocalDate.parse("2026-02-01")
    }
    whenever(repository.findByPrisonerNumber("A1234BC")).thenReturn(listOf(stored, disposed))

    val result = service.getByPrisonerNumber("A1234BC", statuses = listOf(ContainerStatus.DISPOSED))

    assertThat(result).singleElement().satisfies({
      assertThat(it.currentStatus).isEqualTo(ContainerStatus.DISPOSED)
      assertThat(it.currentSealNumber).isEqualTo("SEALB")
    })
  }

  @Test
  fun `getByPrisonerNumber shows stored property as due for return from a day before the confirmed release date`() {
    whenever(prisonerSearchClient.getPrisoner("A1234BC"))
      .thenReturn(prisoner(prisonId = "LEI").copy(confirmedReleaseDate = LocalDate.now().plusDays(1)))
    whenever(repository.findByPrisonerNumber("A1234BC")).thenReturn(listOf(containerAt("LEI", "SEALA")))

    assertThat(service.getByPrisonerNumber("A1234BC")).singleElement().satisfies({
      assertThat(it.currentStatus).isEqualTo(ContainerStatus.DUE_FOR_RETURN)
    })
  }

  @Test
  fun `getByPrisonerNumber leaves stored property stored when the confirmed release date is further off`() {
    whenever(prisonerSearchClient.getPrisoner("A1234BC"))
      .thenReturn(prisoner(prisonId = "LEI").copy(confirmedReleaseDate = LocalDate.now().plusDays(5)))
    whenever(repository.findByPrisonerNumber("A1234BC")).thenReturn(listOf(containerAt("LEI", "SEALA")))

    assertThat(service.getByPrisonerNumber("A1234BC")).singleElement().satisfies({
      assertThat(it.currentStatus).isEqualTo(ContainerStatus.STORED)
    })
  }

  @Test
  fun `getByPrisonerNumber shows a released prisoner's property as due for return`() {
    // The container is persisted STORED because no release event ever reached us (NOMIS-migrated property), or
    // because a later move or reseal reset the status. It is still due back to the person who was released.
    whenever(prisonerSearchClient.getPrisoner("A1234BC"))
      .thenReturn(prisoner(prisonId = "OUT", lastMovementTypeCode = "REL").copy(confirmedReleaseDate = LocalDate.now().minusDays(1)))
    whenever(repository.findByPrisonerNumber("A1234BC")).thenReturn(listOf(containerAt("LEI", "SEALA")))

    assertThat(service.getByPrisonerNumber("A1234BC")).singleElement().satisfies({
      assertThat(it.currentStatus).isEqualTo(ContainerStatus.DUE_FOR_RETURN)
    })
  }

  @Test
  fun `getByPrisonerNumber shows a released prisoner's property as due for return with no release date recorded`() {
    whenever(prisonerSearchClient.getPrisoner("A1234BC")).thenReturn(prisoner(prisonId = "OUT", lastMovementTypeCode = "REL"))
    whenever(repository.findByPrisonerNumber("A1234BC")).thenReturn(listOf(containerAt("LEI", "SEALA")))

    assertThat(service.getByPrisonerNumber("A1234BC")).singleElement().satisfies({
      assertThat(it.currentStatus).isEqualTo(ContainerStatus.DUE_FOR_RETURN)
    })
  }

  @Test
  fun `getByPrisonerNumber shows property at a prison the prisoner has left as due for transfer out`() {
    // Again with no transfer-out event on the container: the owner having moved is what matters.
    whenever(prisonerSearchClient.getPrisoner("A1234BC")).thenReturn(prisoner(prisonId = "MDI"))
    whenever(repository.findByPrisonerNumber("A1234BC")).thenReturn(listOf(containerAt("LEI", "SEALA")))

    assertThat(service.getByPrisonerNumber("A1234BC")).singleElement().satisfies({
      assertThat(it.currentStatus).isEqualTo(ContainerStatus.DUE_FOR_TRANSFER_OUT)
      // The container carries no destination of its own, so it falls back to where the owner actually is -
      // otherwise the row would say "due for transfer out" to nowhere.
      assertThat(it.receivingPrisonId).isEqualTo("MDI")
    })
  }

  @Test
  fun `getByPrisonerNumber shows property as stored again once the prisoner is back, despite a stale transfer-out event`() {
    val container = containerAt("LEI", "SEALA").apply {
      events.add(PropertyEvent(this, PropertyEventType.PRISONER_RECEIVED, LocalDateTime.parse("2026-02-01T09:00:00"), "SYS", fromPrisonId = "LEI", toPrisonId = "MDI"))
      refreshDerivedState()
    }
    whenever(repository.findByPrisonerNumber("A1234BC")).thenReturn(listOf(container))

    assertThat(service.getByPrisonerNumber("A1234BC")).singleElement().satisfies({
      assertThat(it.currentStatus).isEqualTo(ContainerStatus.STORED)
    })
  }

  @Test
  fun `getByPrisonerNumber keeps the container's own status when the prisoner cannot be resolved`() {
    whenever(prisonerSearchClient.getPrisoner("A1234BC")).thenReturn(null)
    whenever(repository.findByPrisonerNumber("A1234BC")).thenReturn(listOf(containerAt("LEI", "SEALA")))

    assertThat(service.getByPrisonerNumber("A1234BC")).singleElement().satisfies({
      assertThat(it.currentStatus).isEqualTo(ContainerStatus.STORED)
    })
  }

  @Test
  fun `getByPrisonerNumber filters on the status shown, not the persisted one`() {
    // The bug this closes: filtering by the status on screen used to drop the rows showing it.
    whenever(prisonerSearchClient.getPrisoner("A1234BC")).thenReturn(prisoner(prisonId = "OUT", lastMovementTypeCode = "REL"))
    whenever(repository.findByPrisonerNumber("A1234BC")).thenReturn(listOf(containerAt("LEI", "SEALA")))

    assertThat(service.getByPrisonerNumber("A1234BC", statuses = listOf(ContainerStatus.DUE_FOR_RETURN))).hasSize(1)
    assertThat(service.getByPrisonerNumber("A1234BC", statuses = listOf(ContainerStatus.STORED))).isEmpty()
  }

  @Test
  fun `getByPrisonerNumber keeps disposal ahead of the owner's location`() {
    whenever(prisonerSearchClient.getPrisoner("A1234BC")).thenReturn(prisoner(prisonId = "OUT", lastMovementTypeCode = "REL"))
    whenever(repository.findByPrisonerNumber("A1234BC"))
      .thenReturn(listOf(containerAt("LEI", "SEALA").apply { proposedDisposalDate = LocalDate.now().minusDays(1) }))

    assertThat(service.getByPrisonerNumber("A1234BC")).singleElement().satisfies({
      assertThat(it.currentStatus).isEqualTo(ContainerStatus.DISPOSAL_REQUIRED)
    })
  }

  @Test
  fun `getByPrisonerNumber sorts by last-updated date in the requested direction`() {
    val older = containerAt("LEI", "OLD", eventTime = LocalDateTime.parse("2026-01-01T09:00:00"))
    val newer = containerAt("LEI", "NEW", eventTime = LocalDateTime.parse("2026-03-01T09:00:00"))
    whenever(repository.findByPrisonerNumber("A1234BC")).thenReturn(listOf(older, newer))

    assertThat(service.getByPrisonerNumber("A1234BC", sortDirection = Sort.Direction.DESC).map { it.currentSealNumber })
      .containsExactly("NEW", "OLD")
    assertThat(service.getByPrisonerNumber("A1234BC", sortDirection = Sort.Direction.ASC).map { it.currentSealNumber })
      .containsExactly("OLD", "NEW")
  }

  @Test
  fun `getByPrisonerNumber flags property not held in the prisoner's current prison`() {
    whenever(prisonerSearchClient.getPrisoner("A1234BC")).thenReturn(prisoner(prisonId = "MDI"))
    whenever(repository.findByPrisonerNumber("A1234BC")).thenReturn(listOf(containerAt("LEI", "SEALA")))

    assertThat(service.getByPrisonerNumber("A1234BC")).singleElement().satisfies({
      assertThat(it.inPrisonersCurrentPrison).isFalse()
      // The prisoner's current establishment is still surfaced even though none of their property is held there.
      assertThat(it.prisonerCurrentPrisonId).isEqualTo("MDI")
      assertThat(it.prisonerCurrentPrisonName).isEqualTo("Moorland (HMP)")
      assertThat(it.prisonName).isEqualTo("Leeds (HMP)")
    })
  }

  @Test
  fun `getByPrisonerNumber leaves names null when the prisoner cannot be resolved`() {
    whenever(prisonerSearchClient.getPrisoner("A1234BC")).thenReturn(null)
    whenever(repository.findByPrisonerNumber("A1234BC")).thenReturn(listOf(containerAt("LEI", "SEALA")))

    assertThat(service.getByPrisonerNumber("A1234BC")).singleElement().satisfies({
      assertThat(it.prisonerName).isNull()
      assertThat(it.prisonerCurrentPrisonId).isNull()
      assertThat(it.prisonerCurrentPrisonName).isNull()
      assertThat(it.prisonerMovementStatus).isNull()
      assertThat(it.inPrisonersCurrentPrison).isFalse()
    })
  }

  @Test
  fun `getByPrisonerNumber surfaces the prisoner's movement status - in transit and released`() {
    whenever(repository.findByPrisonerNumber("A1234BC")).thenReturn(listOf(containerAt("LEI", "SEALA")))

    whenever(prisonerSearchClient.getPrisoner("A1234BC")).thenReturn(prisoner(prisonId = "TRN", lastMovementTypeCode = "TRN"))
    assertThat(service.getByPrisonerNumber("A1234BC")).singleElement().satisfies({
      assertThat(it.prisonerMovementStatus).isEqualTo(PrisonerMovementStatus.IN_TRANSIT)
    })

    whenever(prisonerSearchClient.getPrisoner("A1234BC")).thenReturn(prisoner(prisonId = "OUT", lastMovementTypeCode = "REL"))
    assertThat(service.getByPrisonerNumber("A1234BC")).singleElement().satisfies({
      assertThat(it.prisonerMovementStatus).isEqualTo(PrisonerMovementStatus.RELEASED)
    })
  }

  @Test
  fun `getPrisonPropertySummary sums remaining capacity across locations for available spaces`() {
    // Box 1 (capacity 10) holds 8 -> 2 spaces; Box 2 (capacity 20) holds 4 -> 16 spaces; Box 3 empty
    // (capacity 5) -> 5 spaces. 12 containers stored on-site; 23 spaces remain.
    val box1 = UUID.randomUUID()
    val box2 = UUID.randomUUID()
    val box3 = UUID.randomUUID()
    whenever(repository.countContainersByLocation("LEI")).thenReturn(listOf(locationCount(box1, 8), locationCount(box2, 4)))
    whenever(locationsClient.getPropertyLocations("LEI")).thenReturn(
      listOf(propertyLocation(box1, 10), propertyLocation(box2, 20), propertyLocation(box3, 5)),
    )
    whenever(repository.countActiveByPrisonerAndStatus(eq("LEI"), any())).thenReturn(
      listOf(
        prisonerStatusCount("A0001AA", ContainerStatus.DUE_FOR_TRANSFER_OUT, 80),
        prisonerStatusCount("B0002BB", ContainerStatus.DUE_FOR_RETURN, 36),
      ),
    )
    whenever(prisonerSearchClient.getPrisoners(any())).thenReturn(
      mapOf(
        // Moved on, so their property is genuinely due to follow them.
        "A0001AA" to prisoner(prisonId = "MDI", prisonerNumber = "A0001AA"),
        "B0002BB" to prisoner(prisonId = "OUT", lastMovementTypeCode = "REL", prisonerNumber = "B0002BB"),
      ),
    )
    whenever(repository.countDueForDisposal(eq("LEI"), any())).thenReturn(40)

    val summary = service.getPrisonPropertySummary("LEI")

    assertThat(summary.availableStorageSpaces).isEqualTo(23)
    assertThat(summary.storedOnSite).isEqualTo(12)
    assertThat(summary.dueToTransferOut).isEqualTo(80)
    assertThat(summary.dueToBeReturned).isEqualTo(36)
    assertThat(summary.dueToBeDisposed).isEqualTo(40)
  }

  @Test
  fun `getPrisonPropertySummary clears a stale transfer-out flag for an owner who is back, but not a due for return`() {
    whenever(repository.countContainersByLocation("LEI")).thenReturn(emptyList())
    whenever(locationsClient.getPropertyLocations("LEI")).thenReturn(emptyList())
    whenever(repository.countDueForDisposal(eq("LEI"), any())).thenReturn(0)
    whenever(repository.countActiveByPrisonerAndStatus(eq("LEI"), any())).thenReturn(
      listOf(
        prisonerStatusCount("A0001AA", ContainerStatus.DUE_FOR_TRANSFER_OUT, 8),
        prisonerStatusCount("B0002BB", ContainerStatus.DUE_FOR_RETURN, 5),
      ),
    )
    // Both owners are here: A0001AA left and came back, so their flag is stale; B0002BB's property was flagged
    // by a real release or death event, which their showing as present does not undo.
    whenever(prisonerSearchClient.getPrisoners(any())).thenReturn(
      mapOf(
        "A0001AA" to prisoner(prisonId = "LEI", prisonerNumber = "A0001AA"),
        "B0002BB" to prisoner(prisonId = "LEI", prisonerNumber = "B0002BB"),
      ),
    )

    val summary = service.getPrisonPropertySummary("LEI")

    assertThat(summary.dueToTransferOut).isEqualTo(0)
    assertThat(summary.dueToBeReturned).isEqualTo(5)
  }

  @Test
  fun `getPrisonPropertySummary counts stored property for prisoners about to be released as due to be returned`() {
    whenever(repository.countContainersByLocation("LEI")).thenReturn(emptyList())
    whenever(locationsClient.getPropertyLocations("LEI")).thenReturn(emptyList())
    whenever(repository.countDueForDisposal(eq("LEI"), any())).thenReturn(0)
    whenever(repository.countActiveByPrisonerAndStatus(eq("LEI"), any())).thenReturn(
      listOf(
        // Already flagged due for return by a real release event.
        prisonerStatusCount("A0001AA", ContainerStatus.DUE_FOR_RETURN, 4),
        // Stored property for three prisoners: one released tomorrow, one much later, one already released.
        prisonerStatusCount("B0002BB", ContainerStatus.STORED, 3),
        prisonerStatusCount("C0003CC", ContainerStatus.STORED, 5),
        prisonerStatusCount("D0004DD", ContainerStatus.STORED, 7),
      ),
    )
    whenever(prisonerSearchClient.getPrisoners(any())).thenReturn(
      mapOf(
        "A0001AA" to prisoner(prisonId = "LEI", prisonerNumber = "A0001AA"),
        "B0002BB" to prisoner(prisonId = "LEI", confirmedReleaseDate = LocalDate.now().plusDays(1), prisonerNumber = "B0002BB"),
        "C0003CC" to prisoner(prisonId = "LEI", confirmedReleaseDate = LocalDate.now().plusMonths(6), prisonerNumber = "C0003CC"),
        // Already out: their stored property is due back to them too, which is the bug this fixes - it used to
        // read "stored" on the establishment list and "due for transfer out" on the person view.
        "D0004DD" to prisoner(prisonId = "OUT", lastMovementTypeCode = "REL", confirmedReleaseDate = LocalDate.now(), prisonerNumber = "D0004DD"),
      ),
    )

    // 4 already flagged (their owner being present does not undo a recorded release) + 3 releasing tomorrow
    // + 7 already released. The 5 releasing in six months stay stored.
    assertThat(service.getPrisonPropertySummary("LEI").dueToBeReturned).isEqualTo(14)
  }

  @Test
  fun `getPrisonPropertySummary counts property for a prisoner who has moved on as due to transfer out`() {
    whenever(repository.countContainersByLocation("LEI")).thenReturn(emptyList())
    whenever(locationsClient.getPropertyLocations("LEI")).thenReturn(emptyList())
    whenever(repository.countDueForDisposal(eq("LEI"), any())).thenReturn(0)
    whenever(repository.countActiveByPrisonerAndStatus(eq("LEI"), any())).thenReturn(
      listOf(
        prisonerStatusCount("A0001AA", ContainerStatus.STORED, 3),
        // A stale flag: the owner left and came back, so their property here is simply stored again.
        prisonerStatusCount("B0002BB", ContainerStatus.DUE_FOR_TRANSFER_OUT, 2),
      ),
    )
    whenever(prisonerSearchClient.getPrisoners(any())).thenReturn(
      mapOf(
        // Moved to Moorland with no transfer-out event recorded here - typical of NOMIS-migrated property.
        "A0001AA" to prisoner(prisonId = "MDI", prisonerNumber = "A0001AA"),
        "B0002BB" to prisoner(prisonId = "LEI", prisonerNumber = "B0002BB"),
      ),
    )

    val summary = service.getPrisonPropertySummary("LEI")

    assertThat(summary.dueToTransferOut).isEqualTo(3)
    assertThat(summary.dueToBeReturned).isEqualTo(0)
  }

  @Test
  fun `getPrisonPropertySummary falls back to the persisted statuses when prisoners cannot be resolved`() {
    whenever(repository.countContainersByLocation("LEI")).thenReturn(emptyList())
    whenever(locationsClient.getPropertyLocations("LEI")).thenReturn(emptyList())
    whenever(repository.countDueForDisposal(eq("LEI"), any())).thenReturn(0)
    whenever(repository.countActiveByPrisonerAndStatus(eq("LEI"), any())).thenReturn(
      listOf(
        prisonerStatusCount("A0001AA", ContainerStatus.DUE_FOR_RETURN, 4),
        prisonerStatusCount("B0002BB", ContainerStatus.DUE_FOR_TRANSFER_OUT, 6),
      ),
    )
    // prisoner-search unavailable: a failed chunk yields no prisoners rather than an error.
    whenever(prisonerSearchClient.getPrisoners(any())).thenReturn(emptyMap())

    val summary = service.getPrisonPropertySummary("LEI")

    assertThat(summary.dueToBeReturned).isEqualTo(4)
    assertThat(summary.dueToTransferOut).isEqualTo(6)
  }

  @Test
  fun `getPrisonPropertySummary does not look up prisoners when the prison holds no active property`() {
    whenever(repository.countActiveByPrisonerAndStatus(eq("LEI"), any())).thenReturn(emptyList())
    whenever(repository.countContainersByLocation("LEI")).thenReturn(emptyList())
    whenever(repository.countDueForDisposal(eq("LEI"), any())).thenReturn(0)
    whenever(locationsClient.getPropertyLocations("LEI")).thenReturn(emptyList())

    assertThat(service.getPrisonPropertySummary("LEI").dueToBeReturned).isEqualTo(0)
    verify(prisonerSearchClient, never()).getPrisoners(any())
  }

  @Test
  fun `getPrisonPropertySummary floors a location's spaces at zero when it is over capacity`() {
    // Box 1 (capacity 10) is over capacity holding 30 -> contributes 0, not negative; Box 2 (capacity 5)
    // empty -> 5 spaces. So 5 spaces remain overall despite 30 stored.
    val box1 = UUID.randomUUID()
    val box2 = UUID.randomUUID()
    whenever(repository.countContainersByLocation("LEI")).thenReturn(listOf(locationCount(box1, 30)))
    whenever(locationsClient.getPropertyLocations("LEI")).thenReturn(
      listOf(propertyLocation(box1, 10), propertyLocation(box2, 5)),
    )
    whenever(repository.countActiveByPrisonerAndStatus(eq("LEI"), any())).thenReturn(emptyList())
    whenever(repository.countDueForDisposal(eq("LEI"), any())).thenReturn(0)

    val summary = service.getPrisonPropertySummary("LEI")

    assertThat(summary.availableStorageSpaces).isEqualTo(5)
    assertThat(summary.storedOnSite).isEqualTo(30)
  }

  @Test
  fun `getPrisonPropertySummary returns zero counts for a prison with no property or locations`() {
    whenever(repository.countActiveByPrisonerAndStatus(eq("LEI"), any())).thenReturn(emptyList())
    whenever(repository.countContainersByLocation("LEI")).thenReturn(emptyList())
    whenever(repository.countDueForDisposal(eq("LEI"), any())).thenReturn(0)
    whenever(locationsClient.getPropertyLocations("LEI")).thenReturn(emptyList())

    assertThat(service.getPrisonPropertySummary("LEI"))
      .isEqualTo(PrisonPropertySummaryDto(availableStorageSpaces = 0, storedOnSite = 0, dueToTransferOut = 0, dueToBeReturned = 0, dueToBeDisposed = 0))
  }

  @Test
  fun `getPrisonProperty groups a page of containers by prisoner, enriched from the denormalised columns`() {
    whenever(prisonerSearchClient.getPrisoners(any())).thenReturn(
      mapOf(
        "A1234BC" to prisoner(prisonId = "LEI"),
        "B2345CD" to Prisoner("B2345CD", "Sam", "Jones", "MDI", "Moorland (HMP)", "B-2-002", null),
      ),
    )
    whenever(repository.findPrisonerNumbersPage(eq("LEI"), any(), any()))
      .thenReturn(PageImpl(listOf("A1234BC", "B2345CD"), PAGE, 2))
    whenever(repository.findContainers(eq("LEI"), any(), eq(listOf("A1234BC", "B2345CD")))).thenReturn(
      listOf(
        containerWithHistory(),
        containerAt("LEI", "SEALA", prisonerNumber = "A1234BC"),
        containerAt("LEI", "SEALB", prisonerNumber = "B2345CD"),
      ),
    )

    val page = service.getPrisonProperty("LEI", pageable = PAGE)

    assertThat(page.totalElements).isEqualTo(2)
    assertThat(page.content).hasSize(2)
    assertThat(page.content[0]).satisfies({
      assertThat(it.prisonerNumber).isEqualTo("A1234BC")
      assertThat(it.prisonerName).isEqualTo("John Smith")
      assertThat(it.prisonerCurrentPrisonId).isEqualTo("LEI")
      assertThat(it.prisonerCurrentPrisonName).isEqualTo("Leeds (HMP)")
      assertThat(it.containers).hasSize(2)
      assertThat(it.containers).allSatisfy({ c -> assertThat(c.inPrisonersCurrentPrison).isTrue() })
      assertThat(it.containers.first { c -> c.currentSealNumber == "SEAL002" }.locationDescription).isEqualTo("Reception Property Store")
    })
    assertThat(page.content[1]).satisfies({
      assertThat(it.prisonerNumber).isEqualTo("B2345CD")
      assertThat(it.prisonerName).isEqualTo("Sam Jones")
      assertThat(it.containers).singleElement().satisfies({ c -> assertThat(c.inPrisonersCurrentPrison).isFalse() })
    })
  }

  @Test
  fun `getPrisonProperty resolves who is at the prison when asked for incoming property`() {
    whenever(prisonerSearchClient.getPrisonRoll("LEI")).thenReturn(PrisonRoll(setOf("A1234BC", "B2345CD"), 2))
    whenever(repository.findPrisonerNumbersPage(eq("LEI"), any(), any())).thenReturn(PageImpl(emptyList(), PAGE, 0))

    service.getPrisonProperty("LEI", includeTransferIn = true, pageable = PAGE)

    verify(repository).findPrisonerNumbersPage(
      eq("LEI"),
      check { assertThat(it.incomingPrisonerNumbers).containsExactlyInAnyOrder("A1234BC", "B2345CD") },
      any(),
    )
  }

  @Test
  fun `getPrisonProperty does not resolve the prison roll unless incoming property is asked for`() {
    whenever(repository.findPrisonerNumbersPage(eq("LEI"), any(), any())).thenReturn(PageImpl(emptyList(), PAGE, 0))

    service.getPrisonProperty("LEI", pageable = PAGE)

    // The common unfiltered page must cost no more than it did before incoming property was owner-driven.
    verify(prisonerSearchClient, never()).getPrisonRoll(any())
  }

  @Test
  fun `getPrisonProperty leaves the roll unresolved when prisoner-search cannot supply it`() {
    whenever(prisonerSearchClient.getPrisonRoll("LEI")).thenReturn(null)
    whenever(repository.findPrisonerNumbersPage(eq("LEI"), any(), any())).thenReturn(PageImpl(emptyList(), PAGE, 0))

    service.getPrisonProperty("LEI", includeTransferIn = true, pageable = PAGE)

    // Null rather than empty: the filter then matches only the destinations the containers record, instead of
    // concluding that nobody is here and showing nothing.
    verify(repository).findPrisonerNumbersPage(
      eq("LEI"),
      check { assertThat(it.incomingPrisonerNumbers).isNull() },
      any(),
    )
  }

  @Test
  fun `getPrisonProperty does not use the prison roll to name prisoners on the page`() {
    // The roll carries numbers only, so reusing it for enrichment would leave every incoming row nameless and
    // its status mislabelled - the page's own lookup has to happen regardless.
    whenever(prisonerSearchClient.getPrisonRoll("LEI")).thenReturn(PrisonRoll(setOf("A1234BC"), 1))
    whenever(prisonerSearchClient.getPrisoners(any())).thenReturn(mapOf("A1234BC" to prisoner(prisonId = "MDI")))
    whenever(repository.findPrisonerNumbersPage(eq("LEI"), any(), any())).thenReturn(PageImpl(listOf("A1234BC"), PAGE, 1))
    whenever(repository.findContainers(eq("LEI"), any(), eq(listOf("A1234BC"))))
      .thenReturn(listOf(containerAt("LEI", "SEALA", prisonerNumber = "A1234BC")))

    val group = service.getPrisonProperty("LEI", includeTransferIn = true, pageable = PAGE).content.single()

    assertThat(group.prisonerName).isEqualTo("John Smith")
    verify(prisonerSearchClient).getPrisoners(listOf("A1234BC"))
  }

  @Test
  fun `getPrisonProperty shows stored property as due for return when the owner is about to be released`() {
    // Same rule as the person view, so the establishment list and the prisoner page agree.
    whenever(prisonerSearchClient.getPrisoners(any())).thenReturn(
      mapOf("A1234BC" to prisoner(prisonId = "LEI", confirmedReleaseDate = LocalDate.now().plusDays(1))),
    )
    whenever(repository.findPrisonerNumbersPage(eq("LEI"), any(), any()))
      .thenReturn(PageImpl(listOf("A1234BC"), PAGE, 1))
    whenever(repository.findContainers(eq("LEI"), any(), eq(listOf("A1234BC"))))
      .thenReturn(listOf(containerAt("LEI", "SEALA", prisonerNumber = "A1234BC")))

    val containers = service.getPrisonProperty("LEI", pageable = PAGE).content.single().containers

    assertThat(containers).singleElement().satisfies({
      assertThat(it.currentStatus).isEqualTo(ContainerStatus.DUE_FOR_RETURN)
    })
  }

  @Test
  fun `getPrisonProperty leaves stored property alone when release is not imminent`() {
    whenever(prisonerSearchClient.getPrisoners(any())).thenReturn(
      mapOf("A1234BC" to prisoner(prisonId = "LEI", confirmedReleaseDate = LocalDate.now().plusMonths(6))),
    )
    whenever(repository.findPrisonerNumbersPage(eq("LEI"), any(), any()))
      .thenReturn(PageImpl(listOf("A1234BC"), PAGE, 1))
    whenever(repository.findContainers(eq("LEI"), any(), eq(listOf("A1234BC"))))
      .thenReturn(listOf(containerAt("LEI", "SEALA", prisonerNumber = "A1234BC")))

    val containers = service.getPrisonProperty("LEI", pageable = PAGE).content.single().containers

    assertThat(containers).singleElement().satisfies({
      assertThat(it.currentStatus).isEqualTo(ContainerStatus.STORED)
    })
  }

  @Test
  fun `getPrisonProperty personLocation IN_ESTABLISHMENT returns only prisoners currently at the prison, paged in memory`() {
    whenever(repository.findPrisonerNumbers(eq("LEI"), any())).thenReturn(listOf("A1111AA", "B2222BB", "C3333CC"))
    whenever(prisonerSearchClient.getPrisoners(any())).thenReturn(
      mapOf(
        "A1111AA" to prisonerAt("A1111AA", "LEI"),
        "B2222BB" to prisonerAt("B2222BB", "MDI"),
        "C3333CC" to prisonerAt("C3333CC", "OUT"),
      ),
    )
    whenever(repository.findContainers(eq("LEI"), any(), eq(listOf("A1111AA")))).thenReturn(
      listOf(containerAt("LEI", "SEALA", prisonerNumber = "A1111AA")),
    )

    val page = service.getPrisonProperty("LEI", personLocation = PersonLocation.IN_ESTABLISHMENT, pageable = PAGE)

    assertThat(page.totalElements).isEqualTo(1)
    assertThat(page.content).singleElement().satisfies({ assertThat(it.prisonerNumber).isEqualTo("A1111AA") })
    // the person-location path does not use the DB pagination query
    verify(repository, never()).findPrisonerNumbersPage(any(), any(), any())
  }

  @Test
  fun `getPrisonProperty personLocation LEFT_ESTABLISHMENT returns only prisoners no longer at the prison`() {
    whenever(repository.findPrisonerNumbers(eq("LEI"), any())).thenReturn(listOf("A1111AA", "B2222BB", "C3333CC"))
    whenever(prisonerSearchClient.getPrisoners(any())).thenReturn(
      mapOf(
        "A1111AA" to prisonerAt("A1111AA", "LEI"),
        "B2222BB" to prisonerAt("B2222BB", "MDI"),
        "C3333CC" to prisonerAt("C3333CC", "OUT"),
      ),
    )
    whenever(repository.findContainers(eq("LEI"), any(), eq(listOf("B2222BB", "C3333CC")))).thenReturn(
      listOf(
        containerAt("LEI", "SEALB", prisonerNumber = "B2222BB"),
        containerAt("LEI", "SEALC", prisonerNumber = "C3333CC"),
      ),
    )

    val page = service.getPrisonProperty("LEI", personLocation = PersonLocation.LEFT_ESTABLISHMENT, pageable = PAGE)

    assertThat(page.totalElements).isEqualTo(2)
    assertThat(page.content.map { it.prisonerNumber }).containsExactly("B2222BB", "C3333CC")
  }

  @Test
  fun `getPrisonProperty resolves a storage-location term to box location ids by code, local name or path hierarchy`() {
    whenever(locationsClient.getPropertyLocations("LEI")).thenReturn(
      listOf(
        PropertyLocation(id = LOCATION_A, prisonId = "LEI", code = "PB5638", pathHierarchy = "PROP-PB5638", localName = "Reception Box A", locationType = "BOX", capacity = 10),
        PropertyLocation(id = LOCATION_B, prisonId = "LEI", code = "PB0200", pathHierarchy = "PROP-PB0200", localName = "Reception Box B", locationType = "BOX", capacity = 10),
      ),
    )
    whenever(repository.findPrisonerNumbersPage(eq("LEI"), any(), any())).thenReturn(PageImpl(emptyList(), PAGE, 0))

    // by code (case-insensitive)
    service.getPrisonProperty("LEI", storageLocation = "pb5638", pageable = PAGE)
    // by local name
    service.getPrisonProperty("LEI", storageLocation = "Reception Box A", pageable = PAGE)
    // by path hierarchy
    service.getPrisonProperty("LEI", storageLocation = "PROP-PB5638", pageable = PAGE)

    verify(repository, times(3)).findPrisonerNumbersPage(
      eq("LEI"),
      check<PrisonPropertyFilter> {
        assertThat(it.locationIds).containsExactly(LOCATION_A)
        assertThat(it.branstonOnly).isFalse()
      },
      any(),
    )
  }

  @Test
  fun `getPrisonProperty resolves a partial storage-location term, matching every box it appears in`() {
    whenever(locationsClient.getPropertyLocations("LEI")).thenReturn(
      listOf(
        PropertyLocation(id = LOCATION_A, prisonId = "LEI", code = "PB5638", pathHierarchy = "PROP-PB5638", localName = "Reception Box A", locationType = "BOX", capacity = 10),
        PropertyLocation(id = LOCATION_B, prisonId = "LEI", code = "PB0200", pathHierarchy = "PROP-PB0200", localName = "Reception Box B", locationType = "BOX", capacity = 10),
      ),
    )
    whenever(repository.findPrisonerNumbersPage(eq("LEI"), any(), any())).thenReturn(PageImpl(emptyList(), PAGE, 0))

    // part of a code finds the one box it belongs to
    service.getPrisonProperty("LEI", storageLocation = "5638", pageable = PAGE)

    verify(repository).findPrisonerNumbersPage(
      eq("LEI"),
      check<PrisonPropertyFilter> { assertThat(it.locationIds).containsExactly(LOCATION_A) },
      any(),
    )
  }

  @Test
  fun `getPrisonProperty resolves a partial term to every location it matches`() {
    whenever(locationsClient.getPropertyLocations("LEI")).thenReturn(
      listOf(
        PropertyLocation(id = LOCATION_A, prisonId = "LEI", code = "PB5638", pathHierarchy = "PROP-PB5638", localName = "Reception Box A", locationType = "BOX", capacity = 10),
        PropertyLocation(id = LOCATION_B, prisonId = "LEI", code = "PB0200", pathHierarchy = "PROP-PB0200", localName = "Reception Box B", locationType = "BOX", capacity = 10),
      ),
    )
    whenever(repository.findPrisonerNumbersPage(eq("LEI"), any(), any())).thenReturn(PageImpl(emptyList(), PAGE, 0))

    // a term both boxes share returns both, rather than requiring the whole value
    service.getPrisonProperty("LEI", storageLocation = "reception box", pageable = PAGE)

    verify(repository).findPrisonerNumbersPage(
      eq("LEI"),
      check<PrisonPropertyFilter> { assertThat(it.locationIds).containsExactlyInAnyOrder(LOCATION_A, LOCATION_B) },
      any(),
    )
  }

  @Test
  fun `getPrisonProperty resolves a storage-location term with wildcards`() {
    whenever(locationsClient.getPropertyLocations("LEI")).thenReturn(
      listOf(
        PropertyLocation(id = LOCATION_A, prisonId = "LEI", code = "PB5638", pathHierarchy = "PROP-PB5638", localName = "Reception Property Store", locationType = "BOX", capacity = 10),
        PropertyLocation(id = LOCATION_B, prisonId = "LEI", code = "PB0200", pathHierarchy = "PROP-PB0200", localName = "Reception Box B", locationType = "BOX", capacity = 10),
      ),
    )
    whenever(repository.findPrisonerNumbersPage(eq("LEI"), any(), any())).thenReturn(PageImpl(emptyList(), PAGE, 0))

    service.getPrisonProperty("LEI", storageLocation = "re*store", pageable = PAGE)

    verify(repository).findPrisonerNumbersPage(
      eq("LEI"),
      check<PrisonPropertyFilter> { assertThat(it.locationIds).containsExactly(LOCATION_A) },
      any(),
    )
  }

  @Test
  fun `getPrisonProperty resolves a storage-location term matching nothing to no locations`() {
    whenever(locationsClient.getPropertyLocations("LEI")).thenReturn(
      listOf(
        PropertyLocation(id = LOCATION_A, prisonId = "LEI", code = "PB5638", pathHierarchy = "PROP-PB5638", localName = "Reception Box A", locationType = "BOX", capacity = 10),
      ),
    )
    whenever(repository.findPrisonerNumbersPage(eq("LEI"), any(), any())).thenReturn(PageImpl(emptyList(), PAGE, 0))

    service.getPrisonProperty("LEI", storageLocation = "no-such-box", pageable = PAGE)

    verify(repository).findPrisonerNumbersPage(
      eq("LEI"),
      check<PrisonPropertyFilter> { assertThat(it.locationIds).isEmpty() },
      any(),
    )
  }

  @Test
  fun `getPrisonProperty treats the BRANSTON search term as an offsite filter`() {
    whenever(repository.findPrisonerNumbersPage(eq("LEI"), any(), any())).thenReturn(PageImpl(emptyList(), PAGE, 0))

    service.getPrisonProperty("LEI", storageLocation = "Branston", pageable = PAGE)

    verify(repository).findPrisonerNumbersPage(
      eq("LEI"),
      check<PrisonPropertyFilter> {
        assertThat(it.branstonOnly).isTrue()
        assertThat(it.locationIds).isNull()
      },
      any(),
    )
    verify(locationsClient, never()).getPropertyLocations(any())
  }

  @Test
  fun `getPrisonProperty returns an empty page without enrichment when no prisoners match`() {
    whenever(repository.findPrisonerNumbersPage(eq("LEI"), any(), any())).thenReturn(PageImpl(emptyList(), PAGE, 0))

    val page = service.getPrisonProperty("LEI", pageable = PAGE)

    assertThat(page.content).isEmpty()
    assertThat(page.totalElements).isZero()
    verify(prisonerSearchClient, never()).getPrisoners(any())
  }

  @Test
  fun `getPrisonProperty passes multiple container types and includeRemoved through to the filter`() {
    whenever(repository.findPrisonerNumbersPage(eq("LEI"), any(), any())).thenReturn(PageImpl(emptyList(), PAGE, 0))

    service.getPrisonProperty(
      "LEI",
      containerTypes = listOf(ContainerType.STANDARD, ContainerType.VALUABLES),
      includeRemoved = true,
      pageable = PAGE,
    )

    verify(repository).findPrisonerNumbersPage(
      eq("LEI"),
      check<PrisonPropertyFilter> {
        assertThat(it.containerTypes).containsExactly(ContainerType.STANDARD, ContainerType.VALUABLES)
        assertThat(it.includeRemoved).isTrue()
      },
      any(),
    )
  }

  @Test
  fun `getPrisonProperty resolves a free-text query to its storage-location ids for an OR search`() {
    whenever(locationsClient.getPropertyLocations("LEI")).thenReturn(
      listOf(
        PropertyLocation(id = LOCATION_A, prisonId = "LEI", code = "PB5638", pathHierarchy = "PROP-PB5638", localName = "Reception Box A", locationType = "BOX", capacity = 10),
        PropertyLocation(id = LOCATION_B, prisonId = "LEI", code = "PB0200", pathHierarchy = "PROP-PB0200", localName = "Reception Box B", locationType = "BOX", capacity = 10),
      ),
    )
    whenever(repository.findPrisonerNumbersPage(eq("LEI"), any(), any())).thenReturn(PageImpl(emptyList(), PAGE, 0))

    service.getPrisonProperty("LEI", search = "pb5638", pageable = PAGE)

    verify(repository).findPrisonerNumbersPage(
      eq("LEI"),
      check<PrisonPropertyFilter> {
        assertThat(it.search).isEqualTo("pb5638")
        assertThat(it.searchLocationIds).containsExactly(LOCATION_A)
        assertThat(it.searchBranston).isFalse()
      },
      any(),
    )
  }

  @Test
  fun `getPrisonProperty treats a BRANSTON query as an offsite search without a locations lookup`() {
    whenever(repository.findPrisonerNumbersPage(eq("LEI"), any(), any())).thenReturn(PageImpl(emptyList(), PAGE, 0))

    service.getPrisonProperty("LEI", search = "Branston", pageable = PAGE)

    verify(repository).findPrisonerNumbersPage(
      eq("LEI"),
      check<PrisonPropertyFilter> {
        assertThat(it.searchBranston).isTrue()
        assertThat(it.searchLocationIds).isEmpty()
      },
      any(),
    )
    verify(locationsClient, never()).getPropertyLocations(any())
  }

  @Test
  fun `getById returns the container when present`() {
    val container = containerWithHistory()
    whenever(repository.findById(any())).thenReturn(Optional.of(container))

    val result = service.getById(container.id!!)

    assertThat(result.id).isEqualTo(container.id)
    verify(repository).findById(container.id!!)
  }

  @Test
  fun `getById throws when the container is not found`() {
    val id = UUID.randomUUID()
    whenever(repository.findById(id)).thenReturn(Optional.empty())

    assertThatThrownBy { service.getById(id) }
      .isInstanceOf(PropertyContainerNotFoundException::class.java)
      .hasMessageContaining(id.toString())
  }

  @Test
  fun `getEvents returns the container's events newest first mapped to DTOs`() {
    val container = containerWithHistory()
    container.events.forEach { it.id = UUID.randomUUID() }
    whenever(repository.findById(any())).thenReturn(Optional.of(container))

    val result = service.getEvents(container.id!!)

    assertThat(result.map { it.eventType }).containsExactly(
      PropertyEventType.MOVED,
      PropertyEventType.SEAL_CHANGED,
      PropertyEventType.CREATED_SEALED,
    )
    assertThat(result.first().toInternalLocationId).isEqualTo(LOCATION_B)
    assertThat(result.last().sealNumber).isEqualTo("SEAL001")
    assertThat(result.last().fromInternalLocationId).isNull()
    // every event snapshots the container's type
    assertThat(result).allMatch { it.containerType == ContainerType.STANDARD }
    verify(repository).findById(container.id!!)
  }

  @Test
  fun `getEvents resolves the transfer destination prison to a name`() {
    val container = containerAt("LEI", "SEAL001")
    container.events.add(
      PropertyEvent(container, PropertyEventType.TRANSFERRED, baseTime.plusHours(1), "USER1", fromPrisonId = "LEI", toPrisonId = "MDI"),
    )
    container.events.forEach { it.id = UUID.randomUUID() }
    whenever(repository.findById(any())).thenReturn(Optional.of(container))

    val transfer = service.getEvents(container.id!!).first { it.eventType == PropertyEventType.TRANSFERRED }

    assertThat(transfer.toPrisonId).isEqualTo("MDI")
    assertThat(transfer.toPrisonName).isEqualTo("Moorland (HMP)")
    assertThat(transfer.fromPrisonName).isEqualTo("Leeds (HMP)")
  }

  @Test
  fun `getEvents throws when the container is not found`() {
    val id = UUID.randomUUID()
    whenever(repository.findById(id)).thenReturn(Optional.empty())

    assertThatThrownBy { service.getEvents(id) }
      .isInstanceOf(PropertyContainerNotFoundException::class.java)
      .hasMessageContaining(id.toString())
  }

  private fun prisonerStatusCount(prisonerNumber: String, status: ContainerStatus, count: Long): PrisonerStatusContainerCount = object : PrisonerStatusContainerCount {
    override val prisonerNumber = prisonerNumber
    override val status = status
    override val count = count
  }

  private fun locationCount(count: Long): LocationContainerCount = locationCount(UUID.randomUUID(), count)

  private fun locationCount(id: UUID, count: Long): LocationContainerCount = object : LocationContainerCount {
    override val locationId = id
    override val count = count
  }

  private fun propertyLocation(id: UUID, capacity: Int?) = PropertyLocation(
    id = id,
    prisonId = "LEI",
    code = "PB",
    pathHierarchy = "PROP-PB",
    localName = "Box",
    locationType = "BOX",
    capacity = capacity,
  )

  private fun prisoner(
    prisonId: String,
    lastMovementTypeCode: String? = null,
    confirmedReleaseDate: LocalDate? = null,
    prisonerNumber: String = "A1234BC",
  ) = Prisoner(
    prisonerNumber = prisonerNumber,
    firstName = "John",
    lastName = "Smith",
    prisonId = prisonId,
    prisonName = "Leeds (HMP)",
    cellLocation = "A-1-001",
    lastMovementTypeCode = lastMovementTypeCode,
    confirmedReleaseDate = confirmedReleaseDate,
  )

  private fun prisonerAt(number: String, prisonId: String) = Prisoner(
    prisonerNumber = number,
    firstName = "John",
    lastName = "Smith",
    prisonId = prisonId,
    prisonName = null,
    cellLocation = null,
    lastMovementTypeCode = null,
  )

  private fun containerAt(prisonId: String, seal: String, eventTime: LocalDateTime = baseTime, prisonerNumber: String = "A1234BC"): PropertyContainer {
    val container = PropertyContainer(
      prisonerNumber = prisonerNumber,
      prisonId = prisonId,
      containerType = ContainerType.STANDARD,
      createdByUserId = "USER1",
      createDateTime = eventTime,
      currentSealNumber = seal,
      id = UUID.randomUUID(),
    )
    container.events.add(
      PropertyEvent(container, PropertyEventType.CREATED_SEALED, eventTime, "USER1", sealNumber = seal),
    )
    container.refreshDerivedState()
    return container
  }

  private fun containerWithHistory(): PropertyContainer {
    val container = PropertyContainer(
      prisonerNumber = "A1234BC",
      prisonId = "LEI",
      containerType = ContainerType.STANDARD,
      createdByUserId = "USER1",
      currentSealNumber = "SEAL002",
      id = UUID.randomUUID(),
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

  private companion object {
    private val baseTime: LocalDateTime = LocalDateTime.parse("2026-01-01T09:00:00")
    private val LOCATION_A: UUID = UUID.fromString("11111111-1111-1111-1111-111111111111")
    private val LOCATION_B: UUID = UUID.fromString("22222222-2222-2222-2222-222222222222")
    private val PAGE: Pageable = PageRequest.of(0, 20)
  }
}
