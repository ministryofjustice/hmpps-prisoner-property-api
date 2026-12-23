package uk.gov.justice.digital.hmpps.prisonerpropertyapi.integration.wiremock

import com.github.tomakehurst.wiremock.WireMockServer
import com.github.tomakehurst.wiremock.client.WireMock.aResponse
import com.github.tomakehurst.wiremock.client.WireMock.get
import com.github.tomakehurst.wiremock.client.WireMock.urlPathEqualTo
import org.junit.jupiter.api.extension.AfterAllCallback
import org.junit.jupiter.api.extension.BeforeAllCallback
import org.junit.jupiter.api.extension.BeforeEachCallback
import org.junit.jupiter.api.extension.ExtensionContext

class PersonLocationApiExtension :
  BeforeAllCallback,
  AfterAllCallback,
  BeforeEachCallback {
  companion object {
    @JvmField
    val personLocation = PersonLocationApiMockServer()
  }

  override fun beforeAll(context: ExtensionContext) {
    personLocation.start()
  }

  override fun beforeEach(context: ExtensionContext) {
    personLocation.resetAll()
  }

  override fun afterAll(context: ExtensionContext) {
    personLocation.stop()
  }
}

class PersonLocationApiMockServer : WireMockServer(WIREMOCK_PORT) {
  companion object {
    private const val WIREMOCK_PORT = 8094
  }

  fun stubHealthPing(status: Int) {
    stubFor(
      get("/health/ping").willReturn(
        aResponse()
          .withHeader("Content-Type", "application/json")
          .withBody(if (status == 200) """{"status":"UP"}""" else """{"status":"DOWN"}""")
          .withStatus(status),
      ),
    )
  }

  /**
   * Stub the timeline. Each of [periods] is one period of custody, given as its prison stays in order: (prisonId
   * to arrival ISO date-time) pairs. No periods is what the API returns for someone it does not know.
   */
  fun stubGetTimeline(prisonerNumber: String, vararg periods: List<Pair<String, String>>) {
    val periodJson = periods.joinToString(",") { stays ->
      val stayJson = stays.joinToString(",") { (prisonId, arrivedAt) ->
        """{ "prison": { "code": "$prisonId" }, "arrival": { "at": "$arrivedAt", "reason": "Unconvicted Remand" }, "departure": null }"""
      }
      """{ "commencedAt": "${stays.first().second}", "concludedAt": null, "stays": [$stayJson] }"""
    }
    stubTimelineResponse(prisonerNumber, 200, """{ "periods": [$periodJson] }""")
  }

  /** Stub an error status (e.g. 403 before the period of custody role is granted, or 503 when unavailable). */
  fun stubGetTimelineError(prisonerNumber: String, status: Int) = stubTimelineResponse(
    prisonerNumber,
    status,
    """{ "status": $status, "userMessage": "$prisonerNumber" }""",
  )

  private fun stubTimelineResponse(prisonerNumber: String, status: Int, body: String) {
    stubFor(
      get(urlPathEqualTo("/integrations/people/$prisonerNumber/timeline")).willReturn(
        aResponse()
          .withHeader("Content-Type", "application/json")
          .withStatus(status)
          .withBody(body),
      ),
    )
  }
}
