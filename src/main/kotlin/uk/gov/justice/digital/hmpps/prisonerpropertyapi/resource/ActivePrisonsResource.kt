package uk.gov.justice.digital.hmpps.prisonerpropertyapi.resource

import io.swagger.v3.oas.annotations.Operation
import io.swagger.v3.oas.annotations.media.Content
import io.swagger.v3.oas.annotations.media.Schema
import io.swagger.v3.oas.annotations.responses.ApiResponse
import io.swagger.v3.oas.annotations.security.SecurityRequirement
import io.swagger.v3.oas.annotations.tags.Tag
import org.springframework.http.MediaType.APPLICATION_JSON_VALUE
import org.springframework.security.access.prepost.PreAuthorize
import org.springframework.validation.annotation.Validated
import org.springframework.web.bind.annotation.GetMapping
import org.springframework.web.bind.annotation.RequestMapping
import org.springframework.web.bind.annotation.RestController
import uk.gov.justice.digital.hmpps.prisonerpropertyapi.client.PrisonDto
import uk.gov.justice.digital.hmpps.prisonerpropertyapi.service.PrisonRegisterService
import uk.gov.justice.hmpps.kotlin.common.ErrorResponse

@RestController
@Validated
@RequestMapping("/active-prisons", produces = [APPLICATION_JSON_VALUE])
@PreAuthorize("hasRole('ROLE_PRISONER_PROPERTY__RO')")
@Tag(name = "Active prisons")
@SecurityRequirement(name = "bearer-jwt")
class ActivePrisonsResource(
  private val prisonRegisterService: PrisonRegisterService,
) {

  @GetMapping
  @Operation(
    summary = "List the active (operational) prisons",
    description = "Returns a list of active (operational) prisons from prison-register. " +
      "Requires role ROLE_PRISONER_PROPERTY__RO.",
    responses = [
      ApiResponse(responseCode = "200", description = "Active prisons returned"),
      ApiResponse(responseCode = "401", description = "Unauthorized - a valid token was not presented", content = [Content(schema = Schema(implementation = ErrorResponse::class))]),
      ApiResponse(responseCode = "403", description = "Forbidden - the ROLE_PRISONER_PROPERTY__RO role is required", content = [Content(schema = Schema(implementation = ErrorResponse::class))]),
    ],
  )
  fun getActivePrisons(): List<PrisonDto> = prisonRegisterService.getActivePrisons()
}
