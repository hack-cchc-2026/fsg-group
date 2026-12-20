package cl.planhub.core.plan.dto;

import java.io.InputStream;

public record PlanDownload(String filename, long sizeBytes, String contentType, InputStream content) {}
