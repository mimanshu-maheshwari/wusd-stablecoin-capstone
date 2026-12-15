import java.util.concurrent.StructuredTaskScope;

public class StructuredConcurrencyLab {

  record Evidence(
      String bank,
      String chain) {
  }

  public static void main(
      String[] args) throws Exception {

    long start = System.nanoTime();

    try (var scope = StructuredTaskScope.open()) {

      var bank = scope.fork(() -> {

        Thread.sleep(1000);

        return "BANK_EVIDENCE";
      });

      var chain = scope.fork(() -> {

        Thread.sleep(1000);

        return "CHAIN_EVIDENCE";
      });

      scope.join();

      Evidence evidence = new Evidence(
          bank.get(),
          chain.get());

      System.out.println(evidence);
    }

    long elapsed = (System.nanoTime() - start)
        / 1_000_000;

    System.out.println(
        "Elapsed milliseconds: "
            + elapsed);
  }
}
