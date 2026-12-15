package com.mm.wusd.bridge.incident;

import org.springframework.http.HttpStatus;
import org.springframework.web.server.ResponseStatusException;

public final class IncidentErrors {

  private IncidentErrors() {
  }

  public static ResponseStatusException badRequest(String message) {

    return new ResponseStatusException(
        HttpStatus.BAD_REQUEST,
        message);
  }

  public static ResponseStatusException conflict(String message) {

    return new ResponseStatusException(
        HttpStatus.CONFLICT,
        message);
  }

  public static ResponseStatusException forbidden(String message) {

    return new ResponseStatusException(
        HttpStatus.FORBIDDEN,
        message);
  }

  public static ResponseStatusException notFound(String message) {

    return new ResponseStatusException(
        HttpStatus.NOT_FOUND,
        message);
  }

  public static String requireText(
      String value,
      int maximumLength) {

    if (value == null
        || value.isBlank()
        || value.length() > maximumLength) {

      throw badRequest(
          "Missing or invalid text value");
    }

    return value;
  }
}
