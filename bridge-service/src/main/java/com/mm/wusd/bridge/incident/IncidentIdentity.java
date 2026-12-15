package com.mm.wusd.bridge.incident;

import static com.mm.wusd.bridge.incident.IncidentModel.*;

import java.util.Objects;

public final class IncidentIdentity {

  private IncidentIdentity() {
  }

  public static void requireRole(
      Actor actor,
      Role role) {

    Objects.requireNonNull(actor);

    if (actor.role() != role) {
      throw IncidentErrors.forbidden("Required role: " + role);
    }
  }

  public static void requireDifferentActor(
      String originalActor,
      Actor currentActor) {

    if (originalActor.equals(currentActor.id())) {
      throw IncidentErrors.forbidden("Separation of duties violation");
    }
  }
}
