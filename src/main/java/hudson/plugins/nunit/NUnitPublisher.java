package hudson.plugins.nunit;

import edu.umd.cs.findbugs.annotations.NonNull;
import hudson.AbortException;
import hudson.EnvVars;
import hudson.Extension;
import hudson.FilePath;
import hudson.Functions;
import hudson.Launcher;
import hudson.model.AbstractProject;
import hudson.model.Action;
import hudson.model.Job;
import hudson.model.Result;
import hudson.model.Run;
import hudson.model.TaskListener;
import hudson.tasks.BuildStepDescriptor;
import hudson.tasks.BuildStepMonitor;
import hudson.tasks.Publisher;
import hudson.tasks.Recorder;
import hudson.tasks.junit.JUnitResultArchiver;
import hudson.tasks.junit.StdioRetention;
import hudson.tasks.junit.TestResultAction;
import hudson.tasks.test.TestResultProjectAction;
import java.io.IOException;
import java.io.Serializable;
import java.util.UUID;
import jenkins.tasks.SimpleBuildStep;
import org.apache.commons.lang3.BooleanUtils;
import org.jenkinsci.Symbol;
import org.kohsuke.stapler.DataBoundConstructor;
import org.kohsuke.stapler.DataBoundSetter;

/**
 * Class that records NUnit test reports into Jenkins.
 *
 * @author Erik Ramfelt
 */
public class NUnitPublisher extends Recorder implements Serializable, SimpleBuildStep {

    private static final long serialVersionUID = 1L;

    private static final transient String PLUGIN_NUNIT = "/plugin/nunit/";

    private String testResultsPattern;
    private boolean debug = false;
    private boolean keepJUnitReports = false;
    private boolean skipJUnitArchiver = false;
    private Double healthScaleFactor;

    /**
     * <p>Flag that when set, <strong>marks the build as failed if there are
     * no test results</strong>.</p>
     *
     * <p>Defaults to <code>true</code>.</p>
     */
    private boolean failIfNoResults;

    /**
     * <p>Flag that when set, <strong>marks the build as failed if any tests
     * fail</strong>.</p>
     *
     * <p>Defaults to <code>false</code>.</p>
     */
    private boolean failedTestsFailBuild;

    @DataBoundConstructor
    public NUnitPublisher(String testResultsPattern) {
        this.testResultsPattern = testResultsPattern;
        this.failIfNoResults = true;
    }

    public Object readResolve() {
        NUnitPublisher nunitPublisher = new NUnitPublisher(testResultsPattern);
        nunitPublisher.debug = this.debug;
        if (nunitPublisher.debug) {
            nunitPublisher.keepJUnitReports = this.keepJUnitReports;
            nunitPublisher.skipJUnitArchiver = this.skipJUnitArchiver;
        }
        nunitPublisher.failIfNoResults = BooleanUtils.toBooleanDefaultIfNull(this.failIfNoResults, Boolean.TRUE);
        nunitPublisher.failedTestsFailBuild =
                BooleanUtils.toBooleanDefaultIfNull(this.failedTestsFailBuild, Boolean.FALSE);
        return nunitPublisher;
    }

    public String getTestResultsPattern() {
        return testResultsPattern;
    }

    @DataBoundSetter
    public void setTestResultsPattern(String testResultsPattern) {
        this.testResultsPattern = testResultsPattern;
    }

    public boolean getDebug() {
        return debug;
    }

    @DataBoundSetter
    public void setDebug(boolean debug) {
        this.debug = debug;
    }

    public boolean getKeepJUnitReports() {
        return keepJUnitReports;
    }

    @DataBoundSetter
    public void setKeepJUnitReports(boolean keepJUnitReports) {
        if (debug) {
            this.keepJUnitReports = keepJUnitReports;
        }
    }

    public double getHealthScaleFactor() {
        return healthScaleFactor == null ? 1.0 : healthScaleFactor;
    }

    @DataBoundSetter
    public void setHealthScaleFactor(double healthScaleFactor) {
        this.healthScaleFactor = Math.max(0.0, healthScaleFactor);
    }

    public boolean getSkipJUnitArchiver() {
        return skipJUnitArchiver;
    }

    @DataBoundSetter
    public void setSkipJUnitArchiver(boolean skipJUnitArchiver) {
        if (debug) {
            this.skipJUnitArchiver = skipJUnitArchiver;
        }
    }

    public boolean getFailIfNoResults() {
        return failIfNoResults;
    }

    @DataBoundSetter
    public void setFailIfNoResults(boolean failIfNoResults) {
        this.failIfNoResults = failIfNoResults;
    }

    public boolean getFailedTestsFailBuild() {
        return failedTestsFailBuild;
    }

    @DataBoundSetter
    public void setFailedTestsFailBuild(boolean failedTestsFailBuild) {
        this.failedTestsFailBuild = failedTestsFailBuild;
    }

    @Override
    @SuppressWarnings("rawtypes")
    public Action getProjectAction(AbstractProject<?, ?> project) {
        TestResultProjectAction action = project.getAction(TestResultProjectAction.class);
        if (action == null) {
            return new TestResultProjectAction((Job) project);
        } else {
            return action;
        }
    }

    public BuildStepMonitor getRequiredMonitorService() {
        return BuildStepMonitor.NONE;
    }

    private void recordTestResult(
            String junitFilePattern, Run<?, ?> build, FilePath workspace, Launcher launcher, TaskListener listener)
            throws InterruptedException, IOException {
        JUnitResultArchiver archiver = new JUnitResultArchiver(junitFilePattern);
        archiver.setAllowEmptyResults(!failIfNoResults);
        archiver.setHealthScaleFactor(getHealthScaleFactor());
        archiver.setStdioRetention(StdioRetention.ALL.name());
        archiver.setSkipPublishingChecks(true);
        archiver.perform(build, workspace, launcher, listener);

        TestResultAction action = build.getAction(TestResultAction.class);
        if (failedTestsFailBuild && action != null && action.getFailCount() > 0) {
            build.setResult(Result.FAILURE);
        }
    }

    @Override
    public void perform(
            @NonNull Run<?, ?> run, @NonNull FilePath ws, @NonNull Launcher launcher, @NonNull TaskListener listener)
            throws InterruptedException, IOException {
        if (debug) {
            listener.getLogger().println("NUnit publisher running in debug mode.");
        }
        String junitTempReportsDirectoryName = "tempJunitReports" + UUID.randomUUID();
        String operation = "process";
        boolean completed = false;
        try {
            EnvVars env = run.getEnvironment(listener);
            String resolvedTestResultsPattern = env.expand(testResultsPattern);

            listener.getLogger().println("Recording NUnit tests results");
            NUnitArchiver transformer = new NUnitArchiver(
                    ws.getRemote(),
                    junitTempReportsDirectoryName,
                    listener,
                    resolvedTestResultsPattern,
                    new NUnitReportTransformer(),
                    failIfNoResults);

            if (ws.act(transformer)) {
                if (skipJUnitArchiver) {
                    listener.getLogger().println("Skipping feeding JUnit reports to JUnitArchiver");
                } else {
                    operation = "publish";
                    recordTestResult(junitTempReportsDirectoryName + "/TEST-*.xml", run, ws, launcher, listener);
                }
            } else if (failIfNoResults) {
                run.setResult(Result.FAILURE);
            }
            completed = true;
        } catch (AbortException e) {
            throw e;
        } catch (IOException e) {
            Functions.printStackTrace(e, listener.getLogger());
            throw new AbortException("Failed to " + operation + " NUnit test results: " + e.getMessage());
        } finally {
            if (keepJUnitReports) {
                listener.getLogger().println("Skipping deletion of temporary JUnit reports.");
            } else {
                try {
                    ws.child(junitTempReportsDirectoryName).deleteRecursive();
                } catch (IOException e) {
                    listener.getLogger()
                            .println("Could not delete " + junitTempReportsDirectoryName + ": " + e.getMessage());
                } catch (InterruptedException e) {
                    if (completed) {
                        throw e;
                    }
                    Thread.currentThread().interrupt();
                }
            }
        }
    }

    @Extension
    @Symbol("nunit")
    public static class DescriptorImpl extends BuildStepDescriptor<Publisher> {

        public DescriptorImpl() {
            super(NUnitPublisher.class);
        }

        @Override
        public String getDisplayName() {
            return "Publish NUnit test result report";
        }

        @Override
        public String getHelpFile() {
            return PLUGIN_NUNIT + "help.html";
        }

        @Override
        public boolean isApplicable(@SuppressWarnings("rawtypes") Class<? extends AbstractProject> jobType) {
            return true;
        }
    }
}
