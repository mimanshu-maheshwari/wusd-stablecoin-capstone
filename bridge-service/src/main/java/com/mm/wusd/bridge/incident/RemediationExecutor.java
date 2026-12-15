package com.mm.wusd.bridge.incident;

import static com.mm.wusd.bridge.incident.IncidentModel.*;

import java.util.Objects;
import java.util.UUID;

import org.springframework.stereotype.Service;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.support.TransactionTemplate;

@Service
public class RemediationExecutor {

  private final IncidentStore store;

  private final RemediationGateway gateway;

  private final TransactionTemplate transactions;

  public RemediationExecutor(
      IncidentStore store,
      RemediationGateway gateway,
      PlatformTransactionManager manager) {

    this.store = store;

    this.gateway = gateway;

    this.transactions = new TransactionTemplate(manager);
  }

  public Incident execute(
      UUID incidentId,
      Actor actor) {

    IncidentIdentity.requireRole(
        actor,
        Role.EXECUTOR);

    Command command = Objects.requireNonNull(
        transactions.execute(status -> {

          Incident incident = store.lockIncident(
              incidentId);

          if (incident.state() != State.APPROVED

              && incident.state() != State.EXECUTION_UNCERTAIN

              && incident.state() != State.EXECUTING) {

            throw IncidentErrors.conflict(
                "Incident is not executable");
          }

          Command claimed = store.claim(
              incidentId,
              UUID.randomUUID());

          store.transition(
              incident,
              State.EXECUTING);

          store.appendHistory(
              incidentId,
              "EXECUTION_STARTED",
              actor.id(),
              claimed.commandId()
                  + ":"
                  + claimed.leaseOwner());

          return claimed;
        }));

    ExecutionReceipt receipt;

    try {

      // No database transaction is held
      // while this external operation executes.

      receipt = Objects.requireNonNull(
          gateway.execute(command));

      IncidentErrors.requireText(
          receipt.receipt(),
          10000);

    } catch (RuntimeException exception) {

      return markUncertain(
          command,
          actor,
          exception.getClass()
              .getSimpleName());
    }

    return transactions.execute(status -> {

      Incident incident = store.lockIncident(incidentId);

      if (!store.acknowledge(
          command,
          receipt.receipt())) {

        throw IncidentErrors.conflict(
            "Execution ownership lost");
      }

      UUID evidenceId = store.addEvidence(
          incidentId,
          EvidenceType.EXECUTION_RECEIPT,
          command.commandId().toString(),
          receipt.receipt(),
          actor.id());

      String receiptHash = IncidentHashing.evidenceHash(
          incidentId,
          EvidenceType.EXECUTION_RECEIPT,
          command.commandId().toString(),
          receipt.receipt());

      store.transition(
          incident,
          State.AWAITING_VERIFICATION);

      store.appendHistory(
          incidentId,
          "EXECUTION_ACKNOWLEDGED",
          actor.id(),
          evidenceId + ":" + receiptHash);

      return store.getIncident(
          incidentId);
    });
  }

  private Incident markUncertain(
      Command command,
      Actor actor,
      String error) {

    return transactions.execute(status -> {

      Incident incident = store.lockIncident(
          command.incidentId());

      if (!store.markUncertain(
          command,
          error)) {

        throw IncidentErrors.conflict(
            "Execution ownership lost");
      }

      store.transition(
          incident,
          State.EXECUTION_UNCERTAIN);

      store.appendHistory(
          command.incidentId(),
          "EXECUTION_UNCERTAIN",
          actor.id(),
          command.commandId()
              + ":"
              + error);

      return store.getIncident(
          command.incidentId());
    });
  }
}
