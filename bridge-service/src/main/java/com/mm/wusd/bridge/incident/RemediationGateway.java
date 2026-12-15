package com.mm.wusd.bridge.incident;

import static com.mm.wusd.bridge.incident.IncidentModel.*;

public interface RemediationGateway {

  ExecutionReceipt execute(Command command);
}
