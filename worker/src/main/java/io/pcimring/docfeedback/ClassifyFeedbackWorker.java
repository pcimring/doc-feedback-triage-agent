package io.pcimring.docfeedback;

import com.anthropic.client.AnthropicClient;
import com.anthropic.client.okhttp.AnthropicOkHttpClient;
import com.anthropic.models.messages.Message;
import com.anthropic.models.messages.MessageCreateParams;
import com.anthropic.models.messages.Model;
import com.fasterxml.jackson.databind.ObjectMapper;
import io.camunda.client.annotation.JobWorker;
import io.camunda.client.annotation.Variable;
import java.util.Map;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Component;

@Component
public class ClassifyFeedbackWorker {

  private static final Logger LOG = LoggerFactory.getLogger(ClassifyFeedbackWorker.class);

  private final AnthropicClient anthropicClient;
  private final ObjectMapper objectMapper;
  private final Model model;

  public ClassifyFeedbackWorker(
      @Value("${anthropic.api-key}") String apiKey,
      @Value("${anthropic.model}") String model,
      ObjectMapper objectMapper) {
    this.anthropicClient = AnthropicOkHttpClient.builder().apiKey(apiKey).build();
    this.model = Model.of(model);
    this.objectMapper = objectMapper;
  }

  @JobWorker(type = "classify-feedback")
  public Map<String, Object> classifyFeedback(@Variable String page, @Variable String comment) {
    String prompt =
        """
        You triage feedback left on developer documentation pages. Classify the
        feedback below into exactly one category: "bug", "docs-gap", "question",
        or "spam" (all lowercase, exactly as written).

        Respond with nothing but a single JSON object, no other text, no markdown
        fences, in exactly this shape:
        {"category": "<one of the four categories>", "summary": "<one sentence summary>", "confidence": <number between 0 and 1>}

        Page: %s
        Comment: %s
        """
            .formatted(page, comment);

    MessageCreateParams params =
        MessageCreateParams.builder().model(model).maxTokens(256L).addUserMessage(prompt).build();

    Message response = anthropicClient.messages().create(params);

    String replyText =
        response.content().stream()
            .flatMap(block -> block.text().stream())
            .findFirst()
            .map(textBlock -> textBlock.text())
            .orElseThrow(() -> new IllegalStateException("No text content in Claude's response"));

    LOG.info("Classified '{}' feedback: {}", page, replyText);

    return parseClassification(replyText);
  }

  private Map<String, Object> parseClassification(String replyText) {
    // Claude is instructed to return raw JSON, but strip markdown fences defensively
    // in case a model response wraps it in ```json ... ``` anyway.
    String cleaned = replyText.trim();
    if (cleaned.startsWith("```")) {
      cleaned = cleaned.replaceAll("^```[a-zA-Z]*\\n", "").replaceAll("```$", "").trim();
    }

    try {
      @SuppressWarnings("unchecked")
      Map<String, Object> parsed = objectMapper.readValue(cleaned, Map.class);
      return parsed;
    } catch (Exception e) {
      throw new IllegalStateException(
          "Could not parse Claude's response as JSON: " + replyText, e);
    }
  }
}
