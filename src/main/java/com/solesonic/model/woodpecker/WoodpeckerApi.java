package com.solesonic.model.woodpecker;

import com.fasterxml.jackson.annotation.JsonIgnoreProperties;
import com.fasterxml.jackson.annotation.JsonProperty;

import java.util.List;
import java.util.Map;

/** The parts of Woodpecker's API (v3.21) that the deploy tools use. Woodpecker calls a run a pipeline. */
public final class WoodpeckerApi {

    private WoodpeckerApi() {
    }

    @JsonIgnoreProperties(ignoreUnknown = true)
    public record Repository(long id, String name) {
    }

    @JsonIgnoreProperties(ignoreUnknown = true)
    public record WorkflowName(String name) {
    }

    /** {@code created} and {@code updated} are Unix seconds. A list of runs leaves out {@code workflows}. */
    @JsonIgnoreProperties(ignoreUnknown = true)
    public record Run(long number, String status, long created, long updated, String branch, String commit,
                      Map<String, String> variables,
                      @JsonProperty("selected_workflow") String selectedWorkflow,
                      List<Workflow> workflows) {
        public Run {
            workflows = workflows == null ? List.of() : List.copyOf(workflows);
        }
    }

    @JsonIgnoreProperties(ignoreUnknown = true)
    public record Workflow(String name, String state) {
    }

    public record StartOptions(String branch, String message, Map<String, String> variables) {
    }
}
