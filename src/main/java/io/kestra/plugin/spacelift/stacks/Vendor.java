package io.kestra.plugin.spacelift.stacks;

import java.util.Arrays;
import java.util.List;
import java.util.Map;
import java.util.Optional;

public enum Vendor {
    TERRAFORM("Terraform", "terraform", List.of()),
    OPENTOFU("OpenTofu", "opentofu", List.of()),
    TERRAGRUNT("Terragrunt", "terragrunt", List.of()),
    PULUMI("Pulumi", "pulumi", List.of("loginURL", "stackName")),
    CLOUDFORMATION("CloudFormation", "cloudFormation", List.of("entryTemplateFile", "templateBucket", "stackName", "region")),
    KUBERNETES("Kubernetes", "kubernetes", List.of("namespace")),
    ANSIBLE("Ansible", "ansible", List.of("playbook"));

    private final String apiValue;
    private final String inputKey;
    private final List<String> requiredFields;

    Vendor(String apiValue, String inputKey, List<String> requiredFields) {
        this.apiValue = apiValue;
        this.inputKey = inputKey;
        this.requiredFields = requiredFields;
    }

    List<String> requiredFields() {
        return requiredFields;
    }

    // Terragrunt has two required flags, the other vendors need none or are refused earlier.
    Map<String, Object> defaultConfig() {
        return this == TERRAGRUNT ? Map.of("useRunAll", false, "useSmartSanitization", false) : Map.of();
    }

    String apiValue() {
        return apiValue;
    }

    String inputKey() {
        return inputKey;
    }

    static Optional<Vendor> fromTypename(String typename) {
        return Arrays.stream(values()).filter(vendor -> "StackConfigVendor%s".formatted(vendor.apiValue).equals(typename)).findFirst();
    }
}
