package io.pcimring.docfeedback;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import org.springframework.boot.SpringApplication;
import org.springframework.boot.autoconfigure.SpringBootApplication;

@SpringBootApplication
public class DocFeedbackTriageApplication {

  public static void main(String[] args) throws IOException {
    loadDotEnv();
    SpringApplication.run(DocFeedbackTriageApplication.class, args);
  }

  // Reads .env (gitignored, sits next to pom.xml) into System properties before
  // Spring starts, so ${ANTHROPIC_API_KEY} in application.yaml resolves without
  // ever needing the key exported into the shell.
  private static void loadDotEnv() throws IOException {
    Path envFile = Path.of(".env");
    if (!Files.exists(envFile)) {
      return;
    }
    List<String> lines = Files.readAllLines(envFile);
    for (String line : lines) {
      String trimmed = line.trim();
      if (trimmed.isEmpty() || trimmed.startsWith("#")) {
        continue;
      }
      int eq = trimmed.indexOf('=');
      if (eq < 0) {
        continue;
      }
      String key = trimmed.substring(0, eq).trim();
      String value = trimmed.substring(eq + 1).trim();
      if (System.getProperty(key) == null) {
        System.setProperty(key, value);
      }
    }
  }
}
