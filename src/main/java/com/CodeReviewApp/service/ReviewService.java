package com.CodeReviewApp.service;

import com.CodeReviewApp.model.CodeSubmission;
import com.CodeReviewApp.model.ReviewResult;
import com.CodeReviewApp.repository.ReviewResultRepository;
import jakarta.annotation.PostConstruct;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.core.io.ClassPathResource;
import org.springframework.stereotype.Service;

import java.io.*;
import java.nio.file.*;
import java.time.LocalDateTime;
import java.util.Arrays;
import java.util.Base64;
import java.util.Comparator;
import java.util.List;
import java.util.stream.Collectors;
import java.util.stream.Stream;
import java.util.zip.ZipEntry;
import java.util.zip.ZipInputStream;

@Service
public class ReviewService {

    private static final Logger logger = LoggerFactory.getLogger(ReviewService.class);

    @Autowired
    private ReviewResultRepository resultRepo;

    private Path pmdExecutablePath;
    
    private Path rulesetFilePath;

    @PostConstruct
    private void init() {
        try {
            logger.info("Initializing PMD service...");

            Path tempDir = Files.createTempDirectory("pmd-unzipped-");
            tempDir.toFile().deleteOnExit();
            logger.info("PMD temporary directory created at: {}", tempDir);

            ClassPathResource pmdZipResource = new ClassPathResource("pmd.zip");
            if (!pmdZipResource.exists()) {
                throw new FileNotFoundException("CRITICAL ERROR: pmd.zip not found in src/main/resources/");
            }

            logger.info("Found pmd.zip in classpath. Starting extraction...");
            try (InputStream is = pmdZipResource.getInputStream();
                 ZipInputStream zis = new ZipInputStream(is)) {
                ZipEntry entry;
                while ((entry = zis.getNextEntry()) != null) {
                    Path newPath = tempDir.resolve(entry.getName());
                    if (entry.isDirectory()) {
                        Files.createDirectories(newPath);
                    } else {
                        Files.createDirectories(newPath.getParent());
                        Files.copy(zis, newPath, StandardCopyOption.REPLACE_EXISTING);
                    }
                }
            }
            logger.info("PMD extraction complete.");
            this.rulesetFilePath = tempDir.resolve("ruleset.xml");

            // --- Start of Corrected Code ---
            String os = System.getProperty("os.name").toLowerCase();
            if (os.contains("win")) {
                // This is for your local Windows machine
                this.pmdExecutablePath = tempDir.resolve("bin/pmd.bat");
            } else {
                // This is for the AWS Linux server. It uses the 'pmd' executable.
                this.pmdExecutablePath = tempDir.resolve("bin/pmd"); // CORRECTED PATH
                logger.info("Setting execute permissions on {}", this.pmdExecutablePath);
                Files.setPosixFilePermissions(this.pmdExecutablePath, java.nio.file.attribute.PosixFilePermissions.fromString("rwxr-xr-x"));
            }
            // --- End of Corrected Code ---

            if (Files.exists(this.pmdExecutablePath)) {
                logger.info("SUCCESS: PMD executable is ready at: {}", this.pmdExecutablePath);
            } else {
                throw new FileNotFoundException("CRITICAL ERROR: PMD executable not found after extraction! Searched for: " + this.pmdExecutablePath);
            }

        } catch (IOException e) {
            logger.error("FATAL: Failed to initialize PMD service. Code review will not work.", e);
        }
    }
    
    public ReviewResult analyzeSnippet(CodeSubmission submission) {
        if (pmdExecutablePath == null) {
            return createErrorResult(submission, "PMD service is not initialized. Check the application startup logs for errors.");
        }
        Path tempFile = null;
        try {
            tempFile = Files.createTempFile("review-", ".java");
            Files.writeString(tempFile, submission.getSubmittedCode());
            return runPmd(tempFile, submission);
        } catch (IOException e) {
            return createErrorResult(submission, "Failed to create temporary file for analysis: " + e.getMessage());
        } finally {
            if (tempFile != null) {
                try {
                    Files.deleteIfExists(tempFile);
                } catch (IOException e) {
                    logger.error("Failed to delete temporary file: {}", tempFile, e);
                }
            }
        }
    }

    public ReviewResult analyzeZip(CodeSubmission submission) {
         if (pmdExecutablePath == null) {
            return createErrorResult(submission, "PMD service is not initialized. Check the application startup logs for errors.");
        }
        Path tempDir = null;
        try {
            byte[] zipBytes = Base64.getDecoder().decode(submission.getSubmittedCode());
            tempDir = Files.createTempDirectory("pmd_zip_");

            try (ZipInputStream zis = new ZipInputStream(new ByteArrayInputStream(zipBytes))) {
                ZipEntry entry;
                while ((entry = zis.getNextEntry()) != null) {
                    if (!entry.isDirectory() && entry.getName().endsWith(".java")) {
                        Path filePath = tempDir.resolve(entry.getName());
                        Files.createDirectories(filePath.getParent());
                        Files.copy(zis, filePath, StandardCopyOption.REPLACE_EXISTING);
                    }
                }
            }
            return runPmd(tempDir, submission);
        } catch (IOException | IllegalArgumentException e) {
             return createErrorResult(submission, "Failed to decode or extract ZIP file: " + e.getMessage());
        } finally {
            if (tempDir != null) {
                try (Stream<Path> walk = Files.walk(tempDir)) {
                    walk.sorted(Comparator.reverseOrder()).forEach(path -> {
                        try {
                            Files.delete(path);
                        } catch (IOException e) {
                            logger.error("Failed to delete temp file/dir: {}", path, e);
                        }
                    });
                } catch (IOException e) {
                     logger.error("Failed to walk temp directory for deletion: {}", tempDir, e);
                }
            }
        }
    }

    private ReviewResult runPmd(Path targetPath, CodeSubmission submission) {
        StringBuilder processOutput = new StringBuilder();
        String feedback;
        try {
            ProcessBuilder processBuilder = new ProcessBuilder();
            processBuilder.command(
            	    this.pmdExecutablePath.toAbsolutePath().toString(),
            	    "check",
            	    "-d", targetPath.toAbsolutePath().toString(),
            	    "-f", "text",
            	    "-R", rulesetFilePath.toAbsolutePath().toString()
            	);
            processBuilder.redirectErrorStream(true);
            Process process = processBuilder.start();
            try (BufferedReader reader = new BufferedReader(new InputStreamReader(process.getInputStream()))) {
                String line;
                while ((line = reader.readLine()) != null) {
                    processOutput.append(line).append("\n");
                }
            }
            int exitCode = process.waitFor();
            if (exitCode == 0 || exitCode == 4) {
                String formattedOutput = formatPmdOutput(processOutput.toString());
                feedback = formattedOutput.isEmpty() ? "Review completed: No issues found." : formattedOutput;
            } else {
                feedback = "Error during review. PMD process exited with code " + exitCode + ".\n\nOutput:\n" + processOutput.toString();
            }
        } catch (IOException | InterruptedException e) {
            logger.error("Error running PMD process", e);
            feedback = "An internal error occurred while trying to run the code review: " + e.getMessage();
            if (e instanceof InterruptedException) {
                Thread.currentThread().interrupt();
            }
        }
        return createSuccessResult(submission, feedback);
    }
    
    private String formatPmdOutput(String raw) {
        return Arrays.stream(raw.split("\n"))
                     .filter(line -> line.contains(".java:"))
                     .map(this::parsePmdLine)
                     .collect(Collectors.joining("\n\n"));
    }
    
    private String parsePmdLine(String line) {
        String[] parts = line.split(":", 4);
        if (parts.length >= 4) {
            String file = Paths.get(parts[0]).getFileName().toString();
            String lineNum = parts[1].trim();
            String rule = parts[2].trim();
            String desc = parts[3].trim();
            return String.format("File: %s\nLine: %s\nRule: %s\nDescription: %s", file, lineNum, rule, desc);
        }
        return line;
    }
    
    private ReviewResult createSuccessResult(CodeSubmission submission, String feedback) {
        ReviewResult rr = new ReviewResult();
        rr.setSubmission(submission);
        rr.setIssuesFound(feedback);
        rr.setReviewDate(LocalDateTime.now());
        rr.setSuggestionSummary("PMD static analysis completed.");
        return resultRepo.save(rr);
    }
    
    private ReviewResult createErrorResult(CodeSubmission submission, String errorMessage) {
        ReviewResult rr = new ReviewResult();
        rr.setSubmission(submission);
        rr.setIssuesFound(errorMessage);
        rr.setReviewDate(LocalDateTime.now());
        rr.setSuggestionSummary("Analysis failed.");
        return resultRepo.save(rr);
    }

    public List<ReviewResult> getAllReviews() {
        return resultRepo.findAll();
    }

    public ReviewResult getReviewById(Long id) {
        return resultRepo.findById(id)
                .orElseThrow(() -> new RuntimeException("Review not found with ID: " + id));
    }
}