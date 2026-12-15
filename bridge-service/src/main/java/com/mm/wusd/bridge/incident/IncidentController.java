package com.mm.wusd.bridge.incident;

import static com.mm.wusd.bridge.incident.IncidentModel.*;

import java.util.List;
import java.util.Map;
import java.util.UUID;

import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.web.bind.annotation.*;

@RestController
@RequestMapping("/api/v1/incidents")
@ConditionalOnProperty(prefix = "wusd.incident", name = "enabled", havingValue = "true")
public class IncidentController {

  private final IncidentAuthentication authentication;

  private final IncidentService service;

  private final IncidentStore store;

  private final RemediationExecutor executor;

  public IncidentController(
      IncidentAuthentication authentication,
      IncidentService service,
      IncidentStore store,
      RemediationExecutor executor) {

    this.authentication = authentication;

    this.service = service;

    this.store = store;

    this.executor = executor;
  }

  @PostMapping
  public Incident open(
      @RequestHeader(value = "Authorization", required = false) String authorization,

      @RequestBody OpenRequest request) {

    return service.open(
        request.caseId(),
        authentication.authenticate(
            authorization));
  }

  @PostMapping("/{id}/investigate")
  public Incident investigate(
      @PathVariable UUID id,

      @RequestHeader(value = "Authorization", required = false) String authorization) {

    return service.investigate(
        id,
        authentication.authenticate(
            authorization));
  }

  @PostMapping("/{id}/evidence")
  public Map<String, UUID> evidence(
      @PathVariable UUID id,

      @RequestHeader(value = "Authorization", required = false) String authorization,

      @RequestBody EvidenceRequest request) {

    UUID evidenceId = service.addEvidence(
        id,
        request,
        authentication.authenticate(
            authorization));

    return Map.of(
        "evidenceId",
        evidenceId);
  }

  @PostMapping("/{id}/proposals")
  public Proposal propose(
      @PathVariable UUID id,

      @RequestHeader(value = "Authorization", required = false) String authorization,

      @RequestBody ProposalRequest request) {

    return service.propose(
        id,
        request,
        authentication.authenticate(
            authorization));
  }

  @PostMapping("/{id}/decision")
  public Incident decide(
      @PathVariable UUID id,

      @RequestHeader(value = "Authorization", required = false) String authorization,

      @RequestBody DecisionRequest request) {

    return service.decide(
        id,
        request,
        authentication.authenticate(
            authorization));
  }

  @PostMapping("/{id}/execute")
  public Incident execute(
      @PathVariable UUID id,

      @RequestHeader(value = "Authorization", required = false) String authorization) {

    return executor.execute(
        id,
        authentication.authenticate(
            authorization));
  }

  @PostMapping("/{id}/resolve")
  public Incident resolve(
      @PathVariable UUID id,

      @RequestHeader(value = "Authorization", required = false) String authorization,

      @RequestBody ResolutionRequest request) {

    return service.resolve(
        id,
        request,
        authentication.authenticate(
            authorization));
  }

  @GetMapping("/{id}")
  public Incident incident(
      @PathVariable UUID id,

      @RequestHeader(value = "Authorization", required = false) String authorization) {

    authentication.authenticate(
        authorization);

    return store.getIncident(id);
  }

  @GetMapping("/{id}/history")
  public List<HistoryEvent> history(
      @PathVariable UUID id,

      @RequestHeader(value = "Authorization", required = false) String authorization) {

    authentication.authenticate(
        authorization);

    store.getIncident(id);

    return store.history(id);
  }

  @GetMapping("/{id}/verify-history")
  public Map<String, Boolean> verifyHistory(
      @PathVariable UUID id,

      @RequestHeader(value = "Authorization", required = false) String authorization) {

    authentication.authenticate(
        authorization);

    store.getIncident(id);

    boolean valid = IncidentHashing.verifyHistory(
        id,
        store.history(id));

    return Map.of(
        "valid",
        valid);
  }
}
