package com.mm.wusd.bank;

import org.springframework.http.HttpStatus;
import org.springframework.web.server.ResponseStatusException;

public final class BankErrors {

  private BankErrors() {
  }

  public static ResponseStatusException badRequest(
      String message) {
    return new ResponseStatusException(
        HttpStatus.BAD_REQUEST,
        message);
  }

  public static ResponseStatusException conflict(
      String message) {
    return new ResponseStatusException(
        HttpStatus.CONFLICT,
        message);
  }

  public static ResponseStatusException forbidden(
      String message) {
    return new ResponseStatusException(
        HttpStatus.FORBIDDEN,
        message);
  }

  public static ResponseStatusException notFound(
      String message) {
    return new ResponseStatusException(
        HttpStatus.NOT_FOUND,
        message);
  }
}
