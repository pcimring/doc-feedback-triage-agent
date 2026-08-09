package io.pcimring.docfeedback;

import io.camunda.client.annotation.JobWorker;
import io.camunda.client.annotation.Variable;
import java.util.List;
import java.util.Map;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Component;
import org.springframework.web.client.RestClient;

@Component
public class FileGithubIssueWorker {

  private static final Logger LOG = LoggerFactory.getLogger(FileGithubIssueWorker.class);

  private final RestClient restClient;
  private final String owner;
  private final String repo;

  public FileGithubIssueWorker(
      @Value("${github.token}") String token,
      @Value("${github.owner}") String owner,
      @Value("${github.repo}") String repo) {
    this.owner = owner;
    this.repo = repo;
    this.restClient =
        RestClient.builder()
            .baseUrl("https://api.github.com")
            .defaultHeader("Accept", "application/vnd.github+json")
            .defaultHeader("Authorization", "Bearer " + token)
            .defaultHeader("X-GitHub-Api-Version", "2022-11-28")
            .build();
  }

  @JobWorker(type = "file-github-issue")
  public Map<String, Object> fileGithubIssue(
      @Variable String page,
      @Variable String comment,
      @Variable String category,
      @Variable String summary) {

    String title = "[%s] %s".formatted(category, summary);
    String body =
        """
        **Category:** %s
        **Page:** %s

        %s

        ---
        Original comment: %s
        """
            .formatted(category, page, summary, comment);

    Map<String, Object> requestBody =
        Map.of(
            "title", title,
            "body", body,
            "labels", List.of(category));

    Map<?, ?> response =
        restClient
            .post()
            .uri("/repos/{owner}/{repo}/issues", owner, repo)
            .body(requestBody)
            .retrieve()
            .body(Map.class);

    String issueUrl = (String) response.get("html_url");
    LOG.info("Filed GitHub issue for '{}': {}", page, issueUrl);

    return Map.of("issueUrl", issueUrl);
  }
}
