package com.mm.wusd.bridge.incident;

import static com.mm.wusd.bridge.incident.IncidentModel.*;

import org.springframework.stereotype.Component;

@Component
public class DisabledRemediationGateway
    implements RemediationGateway {

  @Override
  public ExecutionReceipt execute(
      Command command) {

    if (command.action() == Action.NO_FINANCIAL_ACTION) {

      return new ExecutionReceipt(
          "no-financial-action:"
              + command.commandId());
    }

    throw new IllegalStateException(
        "Financial remediation adapter "
            + "has not been authorized");
  }
}
