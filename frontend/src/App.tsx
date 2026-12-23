import {useEffect, useRef, useState, type FormEvent} from "react";
import "./App.css";
import ArchitectureGraph from "./ArchitectureGraph";
import {authFetch, clearAccessToken, getStoredUsername, setAccessToken} from "./auth";
import {
    deleteProject,
    deleteScan,
    renameProject,
    renameScan,
    signupOrLogin,
    subscribeToScanProgress,
} from "./api";

type Project = {
    projectId: string;
    name: string;
    description: string | null;
    createdAt: string;
};

type Scan = {
    scanId: string;
    name: string;
    status: string;
    startedAt: string | null;
    completedAt: string | null;
    parsedFileCount: number | null;
    errorMessage: string | null;
};

type Tab = "projects" | "scans" | "architecture" | "error-analysis" | "exports";

const ACTIVE_TAB_KEY = "codearchify.activeTab";
const VALID_TABS: readonly Tab[] = ["projects", "scans", "architecture", "error-analysis", "exports"];

function loadInitialTab(): Tab {
    try {
        const saved = localStorage.getItem(ACTIVE_TAB_KEY);
        if (saved && VALID_TABS.includes(saved as Tab)) {
            return saved as Tab;
        }
    } catch {
        // Ignore storage errors and fall back to default tab.
    }
    return "projects";
}

type CircularDependency = {
    packages: string[];
    hops: {from: string; to: string; importCount: number}[];
    explanation: string;
    runtimeRisk: boolean;
    severityLabel: string;
};

type CircularDependencyResponse = {
    cycleCount: number;
    cycles: CircularDependency[];
};

type UnreachableMethod = {
    packageName: string | null;
    className: string | null;
    methodName: string | null;
    signature: string | null;
    startLine: number | null;
    endLine: number | null;
};

type UnreachableCodeResponse = {
    unreachableCount: number;
    items: UnreachableMethod[];
};

type RenameTarget =
    | {kind: "project"; id: string}
    | {kind: "scan"; id: string};

type ScanProgress = {
    scanId: string;
    status: string;
    parsedFiles: number;
    totalFiles: number;
    percentage: number;
    errorMessage: string | null;
};

async function api<T>(url: string, options?: RequestInit): Promise<T> {
    const response = await authFetch(url, options);

    if (!response.ok) {
        const message = await response.text();
        throw new Error(message || `Request failed (${response.status})`);
    }

    return response.json() as Promise<T>;
}

function App() {
    const [authenticatedUser, setAuthenticatedUser] = useState<string | null>(getStoredUsername);
    const [authUsername, setAuthUsername] = useState("");
    const [authPassword, setAuthPassword] = useState("");
    const [authBusy, setAuthBusy] = useState(false);
    const [authError, setAuthError] = useState("");
    const progressCleanup = useRef<(() => void) | null>(null);
    const [projects, setProjects] = useState<Project[]>([]);
    const [selectedProjectId, setSelectedProjectId] = useState("");
    const [scans, setScans] = useState<Scan[]>([]);
    const [selectedScanId, setSelectedScanId] = useState("");

    const [projectName, setProjectName] = useState("");
    const [projectDescription, setProjectDescription] = useState("");
    const [zipFile, setZipFile] = useState<File | null>(null);

    const [busy, setBusy] = useState(false);
    const [error, setError] = useState("");
    const [scanProgress, setScanProgress] = useState<ScanProgress | null>(null);
    const [activeTab, setActiveTab] = useState<Tab>(loadInitialTab);

    useEffect(() => {
        try {
            localStorage.setItem(ACTIVE_TAB_KEY, activeTab);
        } catch {
            // Ignore storage errors.
        }
    }, [activeTab]);
    const [circularDeps, setCircularDeps] = useState<{
        scanId: string;
        data: CircularDependencyResponse;
    } | null>(null);
    const [unreachableCode, setUnreachableCode] = useState<{
        scanId: string;
        data: UnreachableCodeResponse;
    } | null>(null);
    const [exporting, setExporting] = useState(false);
    const [renameTarget, setRenameTarget] = useState<RenameTarget | null>(null);
    const [renameValue, setRenameValue] = useState("");

    const selectedProject = projects.find(
        (project) => project.projectId === selectedProjectId,
    );
    const selectedScan = scans.find((scan) => scan.scanId === selectedScanId);

    function logout() {
        progressCleanup.current?.();
        progressCleanup.current = null;
        clearAccessToken();
        setAuthenticatedUser(null);
        setProjects([]);
        setScans([]);
        setSelectedProjectId("");
        setSelectedScanId("");
        setScanProgress(null);
        setCircularDeps(null);
        setUnreachableCode(null);
        setError("");
        setActiveTab("projects");
    }

    async function submitAuth(event: FormEvent<HTMLFormElement>) {
        event.preventDefault();
        setAuthBusy(true);
        setAuthError("");
        try {
            const result = await signupOrLogin(authUsername.toLowerCase(), authPassword);
            setAccessToken(result.token, result.username);
            setAuthenticatedUser(result.username);
            setAuthPassword("");
        } catch (e) {
            setAuthError(e instanceof Error ? e.message : "Could not sign up or log in");
        } finally {
            setAuthBusy(false);
        }
    }

    async function loadScans(projectId: string) {
        console.info("[CodeArchify scan] Loading scan history", {projectId});
        const result = await api<Scan[]>(
            `/api/projects/${encodeURIComponent(projectId)}/scans`,
        );
        console.info("[CodeArchify scan] Scan history loaded", {
            projectId,
            scans: result.map(({scanId, status, parsedFileCount}) => ({scanId, status, parsedFileCount})),
        });

        setScans(result);
        setSelectedScanId((current) => {
            if (current && result.some((scan) => scan.scanId === current)) {
                return current;
            }

            return result.find((scan) => scan.status.toUpperCase() === "COMPLETED")?.scanId
                ?? result[0]?.scanId
                ?? "";
        });
    }

    function openProjectRename() {
        if (!selectedProject) return;

        setRenameTarget({kind: "project", id: selectedProject.projectId});
        setRenameValue(selectedProject.name);
    }

    function openScanRename(scanId: string) {
        const scan = scans.find((item) => item.scanId === scanId);

        setRenameTarget({kind: "scan", id: scanId});
        setRenameValue(scan?.name ?? "");
    }

    function cancelRename() {
        setRenameTarget(null);
        setRenameValue("");
    }

    async function submitRename(event: FormEvent<HTMLFormElement>) {
        event.preventDefault();

        if (!renameTarget) return;

        const name = renameValue.trim();
        if (!name) {
            setError("Name cannot be blank");
            return;
        }

        setBusy(true);
        setError("");

        try {
            if (renameTarget.kind === "project") {
                const updated = await renameProject(renameTarget.id, name);
                setProjects((items) =>
                    items.map((item) =>
                        item.projectId === updated.projectId ? updated : item,
                    ),
                );
            } else {
                const updated = await renameScan(
                    selectedProjectId,
                    renameTarget.id,
                    name,
                );
                setScans((items) =>
                    items.map((item) =>
                        item.scanId === updated.scanId ? updated : item,
                    ),
                );
            }

            setRenameTarget(null);
            setRenameValue("");
        } catch (e) {
            setError(e instanceof Error ? e.message : "Could not rename");
        } finally {
            setBusy(false);
        }
    }

    async function deleteSelectedProject() {
        if (!selectedProjectId) return;

        if (!window.confirm("Delete this project and all associated scans permanently?")) {
            return;
        }

        setBusy(true);
        setError("");

        try {
            await deleteProject(selectedProjectId);

            setProjects((items) => {
                const remaining = items.filter(
                    (item) => item.projectId !== selectedProjectId,
                );
                setSelectedProjectId(remaining[0]?.projectId ?? "");
                return remaining;
            });

            setSelectedScanId("");
            setScans([]);
        } catch (e) {
            setError(e instanceof Error ? e.message : "Could not delete project");
        } finally {
            setBusy(false);
        }
    }

    async function deleteSelectedScan(scanId: string) {
        if (!selectedProjectId) return;

        if (!window.confirm("Delete this scan and all associated analysis data permanently?")) {
            return;
        }

        setBusy(true);
        setError("");

        try {
            await deleteScan(selectedProjectId, scanId);

            setScans((items) => {
                const remaining = items.filter((item) => item.scanId !== scanId);

                if (selectedScanId === scanId) {
                    setSelectedScanId(
                        remaining.find((item) => item.status.toUpperCase() === "COMPLETED")?.scanId
                            ?? remaining[0]?.scanId
                            ?? "",
                    );
                }

                return remaining;
            });
        } catch (e) {
            setError(e instanceof Error ? e.message : "Could not delete scan");
        } finally {
            setBusy(false);
        }
    }

    useEffect(() => {
        const handleAuthExpired = () => {
            logout();
            setAuthError("Your session expired. Please sign in again.");
        };
        window.addEventListener("auth-expired", handleAuthExpired);
        return () => window.removeEventListener("auth-expired", handleAuthExpired);
    }, []);

    useEffect(() => {
        if (!authenticatedUser) return;
        let cancelled = false;

        api<Project[]>("/api/projects")
            .then((result) => {
                if (cancelled) return;

                setProjects(result);
                setSelectedProjectId((current) => {
                    if (current && result.some((project) => project.projectId === current)) {
                        return current;
                    }
                    return result[0]?.projectId ?? "";
                });
            })
            .catch((e: unknown) => {
                if (!cancelled) {
                    setError(e instanceof Error ? e.message : "Could not load projects");
                }
            });

        return () => {
            cancelled = true;
        };
    }, [authenticatedUser]);

    useEffect(() => {
        if (!authenticatedUser || !selectedProjectId) return;

        let cancelled = false;

        api<Scan[]>(`/api/projects/${encodeURIComponent(selectedProjectId)}/scans`)
            .then((result) => {
                if (cancelled) return;

                setScans(result);
                setSelectedScanId(
                    result.find((scan) => scan.status.toUpperCase() === "COMPLETED")?.scanId
                        ?? result[0]?.scanId
                        ?? "",
                );
            })
            .catch((e: unknown) => {
                if (!cancelled) {
                    setError(e instanceof Error ? e.message : "Could not load scans");
                }
            });

        return () => {
            cancelled = true;
        };
    }, [authenticatedUser, selectedProjectId]);

    useEffect(() => {
        if (
            !authenticatedUser
            || activeTab !== "error-analysis"
            || !selectedProjectId
            || !selectedScanId
            || selectedScan?.status.toUpperCase() !== "COMPLETED"
        ) {
            return;
        }

        let cancelled = false;

        Promise.all([
            api<CircularDependencyResponse>(
                `/api/projects/${encodeURIComponent(selectedProjectId)}` +
                `/scans/${encodeURIComponent(selectedScanId)}/analysis/circular-dependencies`,
            ),
            api<UnreachableCodeResponse>(
                `/api/projects/${encodeURIComponent(selectedProjectId)}` +
                `/scans/${encodeURIComponent(selectedScanId)}/analysis/unreachable-code`,
            ),
        ])
            .then(([cycleResult, unreachableResult]) => {
                if (!cancelled) {
                    setCircularDeps({scanId: selectedScanId, data: cycleResult});
                    setUnreachableCode({scanId: selectedScanId, data: unreachableResult});
                }
            })
            .catch((e: unknown) => {
                if (!cancelled) {
                    setError(
                        e instanceof Error
                            ? e.message
                            : "Could not load analysis results",
                    );
                }
            });

        return () => {
            cancelled = true;
        };
    }, [authenticatedUser, activeTab, selectedProjectId, selectedScanId, selectedScan?.status]);

    async function createProject(event: FormEvent<HTMLFormElement>) {
        event.preventDefault();
        setError("");
        setBusy(true);

        try {
            const project = await api<Project>("/api/projects", {
                method: "POST",
                headers: {"Content-Type": "application/json"},
                body: JSON.stringify({
                    name: projectName,
                    description: projectDescription || null,
                }),
            });

            setProjects((current) => [project, ...current]);
            setSelectedProjectId(project.projectId);
            setScans([]);
            setSelectedScanId("");
            setProjectName("");
            setProjectDescription("");
        } catch (e) {
            setError(e instanceof Error ? e.message : "Could not create project");
        } finally {
            setBusy(false);
        }
    }

    async function uploadZip(event: FormEvent<HTMLFormElement>) {
        event.preventDefault();

        if (!selectedProjectId || !zipFile) {
            setError("Select a project and a ZIP file first.");
            return;
        }

        const form = event.currentTarget;

        console.info("[CodeArchify scan] Upload started", {
            projectId: selectedProjectId,
            uploadBytes: zipFile.size,
        });
        setError("");
        setBusy(true);

        try {
            const formData = new FormData();
            formData.append("file", zipFile);

            const result = await api<{scanId: string; status: string}>(
                `/api/projects/${encodeURIComponent(selectedProjectId)}/scans`,
                {method: "POST", body: formData},
            );
            console.info("[CodeArchify scan] Upload accepted", result);

            await loadScans(selectedProjectId);
            setSelectedScanId(result.scanId);
            setScanProgress({
                scanId: result.scanId,
                status: result.status,
                parsedFiles: 0,
                totalFiles: 0,
                percentage: 0,
                errorMessage: null,
            });
            form.reset();
            setZipFile(null);

            const projectId = selectedProjectId;
            progressCleanup.current?.();
            progressCleanup.current = subscribeToScanProgress(
                `/api/projects/${encodeURIComponent(projectId)}/scans/${encodeURIComponent(result.scanId)}/events`,
                (data) => {
                    console.info("[CodeArchify scan] Progress update rendered", data);
                    setScanProgress(data);

                    if (data.status === "COMPLETED" || data.status === "FAILED") {
                        console.info("[CodeArchify scan] Scan reached terminal state", {
                            scanId: data.scanId,
                            status: data.status,
                            parsedFiles: data.parsedFiles,
                            totalFiles: data.totalFiles,
                        });
                        progressCleanup.current?.();
                        progressCleanup.current = null;
                        void loadScans(projectId);
                        if (data.status === "COMPLETED") {
                            setActiveTab("architecture");
                        } else if (data.errorMessage) {
                            setError(data.errorMessage);
                        }
                        setBusy(false);
                        window.setTimeout(() => {
                            setScanProgress((current) =>
                                current?.scanId === data.scanId ? null : current,
                            );
                        }, 3000);
                    }
                },
                (streamError) => {
                    console.error("[CodeArchify scan] Progress stream ended; refreshing scan history", streamError);
                    progressCleanup.current = null;
                    void loadScans(projectId);
                    setBusy(false);
                },
            );
        } catch (e) {
            setError(e instanceof Error ? e.message : "Could not upload ZIP");
            setBusy(false);
        }
    }

    async function exportMermaid() {
        if (!selectedProjectId || !selectedScanId) return;

        setError("");
        setExporting(true);

        try {
            const url =
                `/api/projects/${encodeURIComponent(selectedProjectId)}` +
                `/scans/${encodeURIComponent(selectedScanId)}/diagrams/architecture`;

            const data = await api<{mermaid: string}>(url);
            const blob = new Blob([data.mermaid], {type: "text/plain;charset=utf-8"});
            const objectUrl = URL.createObjectURL(blob);
            const link = document.createElement("a");
            const baseName = (selectedProject?.name ?? "architecture")
                .toLowerCase()
                .replace(/[^a-z0-9]+/g, "-")
                .replace(/^-|-$/g, "");

            link.href = objectUrl;
            link.download = `${baseName || "architecture"}-architecture.mmd`;
            document.body.appendChild(link);
            link.click();
            link.remove();
            URL.revokeObjectURL(objectUrl);
        } catch (e) {
            setError(e instanceof Error ? e.message : "Could not export Mermaid chart");
        } finally {
            setExporting(false);
        }
    }

    async function refreshScans() {
        if (!selectedProjectId) return;

        setError("");
        try {
            await loadScans(selectedProjectId);
        } catch (e) {
            setError(e instanceof Error ? e.message : "Could not refresh scans");
        }
    }

    if (!authenticatedUser) {
        return (
            <div className="app-shell">
                <aside className="drawer">
                    <div className="brand">
                        <strong>CodeArchify</strong>
                        <span>Java architecture explorer</span>
                    </div>
                </aside>
                <main className="main-content auth-main">
                    <header className="page-header">
                        <div>
                            <p className="eyebrow">Code Architecture Intelligence</p>
                            <h1>Sign up or log in</h1>
                            <p>Enter your account details to continue.</p>
                        </div>
                    </header>
                    <div className="auth-content">
                        <section className="card auth-card">
                            <h2>Welcome to CodeArchify</h2>
                            <p className="muted">
                                A new username creates an account. Existing usernames log in with the matching password.
                            </p>
                            {authError && <div className="error-banner" role="alert">{authError}</div>}
                            <form className="form-stack" onSubmit={submitAuth}>
                                <label>
                                    Username
                                    <input
                                        required
                                        minLength={3}
                                        maxLength={12}
                                        pattern="[A-Za-z0-9]{3,12}"
                                        autoComplete="username"
                                        value={authUsername}
                                        onChange={(event) => setAuthUsername(event.target.value.toLowerCase())}
                                        placeholder="3–12 letters or numbers"
                                    />
                                </label>
                                <label>
                                    Password
                                    <input
                                        type="password"
                                        required
                                        minLength={6}
                                        maxLength={12}
                                        autoComplete="current-password"
                                        value={authPassword}
                                        onChange={(event) => setAuthPassword(event.target.value)}
                                        placeholder="6–12 characters"
                                    />
                                </label>
                                <button type="submit" disabled={authBusy}>
                                    {authBusy ? "Please wait…" : "Signup/Login"}
                                </button>
                            </form>
                        </section>
                    </div>
                </main>
            </div>
        );
    }

    return (
        <>
            <div className="app-shell">
                <aside className="drawer">
                    <div className="brand">
                        <strong>CodeArchify</strong>
                        <span>Java architecture explorer</span>
                    </div>

                    <div className="drawer-user">
                        <span className="drawer-username" title={authenticatedUser}>
                            {authenticatedUser}
                        </span>
                        <button type="button" className="drawer-logout" onClick={logout}>
                            Logout
                        </button>
                    </div>

                    <label className="project-picker">
                        <span>Current project</span>
                        <select
                            value={selectedProjectId}
                            onChange={(event) => {
                                setSelectedProjectId(event.target.value);
                                setScans([]);
                                setSelectedScanId("");
                            }}
                        >
                            <option value="">Select a project</option>
                            {projects.map((project) => (
                                <option key={project.projectId} value={project.projectId}>
                                    {project.name}
                                </option>
                            ))}
                        </select>
                    </label>

                    {selectedProject && (
                        <div className="project-actions drawer-project-actions">
                            <button
                                type="button"
                                className="secondary-button"
                                onClick={openProjectRename}
                                disabled={busy}
                            >
                                Rename
                            </button>
                            <button
                                type="button"
                                className="danger-button"
                                onClick={() => void deleteSelectedProject()}
                                disabled={busy}
                            >
                                Delete
                            </button>
                        </div>
                    )}

                    <nav className="drawer-nav" aria-label="Main navigation">
                        {([
                            ["projects", "Projects"],
                            ["scans", "Source Scans"],
                            ["architecture", "Architecture Map"],
                            ["error-analysis", "Code Health"],
                            ["exports", "Exports"],
                        ] as const).map(([tab, label]) => (
                            <button
                                key={tab}
                                type="button"
                                className={`nav-item ${activeTab === tab ? "active" : ""}`}
                                onClick={() => {
                                    setActiveTab(tab);
                                    if (tab !== "scans") {
                                        setScanProgress(null);
                                    }
                                }}
                            >
                                {label}
                            </button>
                        ))}
                    </nav>
                </aside>

                <main className="main-content">
                    <header className="page-header">
                        <div>
                            <p className="eyebrow">Code Architecture Intelligence</p>
                            <h1>
                                {activeTab === "projects" && "Projects"}
                                {activeTab === "scans" && "Source Scans"}
                                {activeTab === "architecture" && "Architecture Map"}
                                {activeTab === "error-analysis" && "Code Health"}
                                {activeTab === "exports" && "Exports"}
                            </h1>
                            {!selectedProject && (
                                <p>Select or create a project to get started.</p>
                            )}
                        </div>

                        {activeTab === "scans" && (
                            <button
                                type="button"
                                className="secondary-button"
                                onClick={() => void refreshScans()}
                                disabled={!selectedProjectId}
                            >
                                Refresh scans
                            </button>
                        )}
                    </header>

                    {error && <div className="error-banner" role="alert">{error}</div>}

                    {activeTab === "projects" && (
                        <div className="content-grid">
                            <section className="card">
                                <h2>Create a project</h2>
                                <p className="muted">Add a project before uploading source code.</p>

                                <form className="form-stack" onSubmit={createProject}>
                                    <label>
                                        Project name
                                        <input
                                            required
                                            value={projectName}
                                            onChange={(event) => setProjectName(event.target.value)}
                                            placeholder="For example, Order Service"
                                        />
                                    </label>
                                    <label>
                                        Description
                                        <textarea
                                            value={projectDescription}
                                            onChange={(event) => setProjectDescription(event.target.value)}
                                            placeholder="Optional"
                                            rows={3}
                                        />
                                    </label>
                                    <button type="submit" disabled={busy}>
                                        {busy ? "Creating…" : "Create project"}
                                    </button>
                                </form>
                            </section>

                            <section className="card">
                                <div className="section-heading">
                                    <h2>Project details</h2>
                                    {selectedProject && (
                                        <div className="project-actions">
                                            <button
                                                type="button"
                                                className="secondary-button"
                                                onClick={openProjectRename}
                                                disabled={busy}
                                            >
                                                Rename
                                            </button>
                                            <button
                                                type="button"
                                                className="danger-button"
                                                onClick={() => void deleteSelectedProject()}
                                                disabled={busy}
                                            >
                                                Delete
                                            </button>
                                        </div>
                                    )}
                                </div>

                                {selectedProject ? (
                                    <dl className="details-list">
                                        <dt>Name</dt><dd>{selectedProject.name}</dd>
                                        <dt>Description</dt>
                                        <dd>{selectedProject.description || "No description"}</dd>
                                        <dt>Project ID</dt>
                                        <dd className="mono">{selectedProject.projectId}</dd>
                                        <dt>Created</dt>
                                        <dd>{new Date(selectedProject.createdAt).toLocaleString()}</dd>
                                    </dl>
                                ) : (
                                    <p className="muted">Create a project or select one from the drawer.</p>
                                )}
                            </section>
                        </div>
                    )}

                    {activeTab === "scans" && (
                        <div className="content-grid">
                            <section className="card">
                                <h2>Upload source ZIP</h2>
                                <p className="muted">
                                    {selectedProject
                                        ? `The archive will be scanned into ${selectedProject.name}.`
                                        : "Select a project in the drawer first."}
                                </p>

                                <form className="form-stack" onSubmit={uploadZip}>
                                    <label>
                                        Java source archive
                                        <input
                                            type="file"
                                            accept=".zip,application/zip"
                                            onChange={(event) => setZipFile(event.target.files?.[0] ?? null)}
                                        />
                                    </label>
                                    <button
                                        type="submit"
                                        disabled={busy || !selectedProjectId || !zipFile}
                                    >
                                        {busy ? "Scanning…" : "Upload and scan"}
                                    </button>
                                </form>

                                {scanProgress && (
                                    <div className="scan-progress" aria-live="polite">
                                        <div className="scan-progress-header">
                                            <span>{scanProgress.status}</span>
                                            <span>
                                                {scanProgress.totalFiles > 0
                                                    ? `${scanProgress.parsedFiles} / ${scanProgress.totalFiles} files (${scanProgress.percentage}%)`
                                                    : "Preparing…"}
                                            </span>
                                        </div>
                                        <div className="progress-track">
                                            <div
                                                className="progress-fill"
                                                style={{width: `${scanProgress.percentage}%`}}
                                            />
                                        </div>
                                    </div>
                                )}
                            </section>

                            <section className="card">
                                <div className="section-heading">
                                    <div>
                                        <h2>Scan history</h2>
                                        <p className="muted">Select a scan to view its status.</p>
                                    </div>
                                    <span className="count-badge">{scans.length}</span>
                                </div>

                                {!selectedProjectId ? (
                                    <p className="muted">Select a project first.</p>
                                ) : scans.length === 0 ? (
                                    <p className="muted">No scans yet. Upload a ZIP to begin.</p>
                                ) : (
                                    <div className="scan-list">
                                        {scans.map((scan) => (
                                            <div
                                                key={scan.scanId}
                                                className={`scan-row ${selectedScanId === scan.scanId ? "selected" : ""}`}
                                            >
                                                <button
                                                    type="button"
                                                    className="scan-main"
                                                    onClick={() => setSelectedScanId(scan.scanId)}
                                                >
                                                    <span>
                                                        <strong>{scan.name || `Scan ${scan.scanId.substring(0, 8)}`}</strong>
                                                        <small>{scan.status}</small>
                                                    </span>
                                                    <span className="muted">
                                                        {scan.parsedFileCount ?? 0} files
                                                    </span>
                                                </button>
                                                <div className="scan-actions">
                                                    <button
                                                        type="button"
                                                        className="secondary-button"
                                                        onClick={() => openScanRename(scan.scanId)}
                                                        disabled={busy}
                                                    >
                                                        Rename
                                                    </button>
                                                    <button
                                                        type="button"
                                                        className="danger-button"
                                                        onClick={() => void deleteSelectedScan(scan.scanId)}
                                                        disabled={busy}
                                                    >
                                                        Delete
                                                    </button>
                                                </div>
                                            </div>
                                        ))}
                                    </div>
                                )}

                                {selectedScan?.errorMessage && (
                                    <p className="error-text">{selectedScan.errorMessage}</p>
                                )}
                            </section>
                        </div>
                    )}

                    {activeTab === "architecture" && (
                        <section className="card diagram-card">
                            <div className="section-heading">
                                <div>
                                    <h2>Architecture diagram</h2>
                                    <p className="muted">Choose a completed scan to view its package and type structure.</p>
                                </div>
                                <select
                                    value={selectedScanId}
                                    onChange={(event) => setSelectedScanId(event.target.value)}
                                    disabled={scans.length === 0}
                                    aria-label="Select scan for architecture diagram"
                                >
                                    <option value="">Select a scan</option>
                                    {scans.map((scan) => (
                                        <option key={scan.scanId} value={scan.scanId}>
                                            {scan.name || `Scan ${scan.scanId.substring(0, 8)}`} — {scan.status}
                                        </option>
                                    ))}
                                </select>
                            </div>

                            {selectedScan && (
                                <p className="scan-summary">
                                    <strong>{selectedScan.name || `Scan ${selectedScan.scanId.substring(0, 8)}`}</strong>
                                    {" · "}Status: <strong>{selectedScan.status}</strong>
                                    {selectedScan.parsedFileCount != null && ` · ${selectedScan.parsedFileCount} Java files`}
                                </p>
                            )}

                            {selectedProjectId && selectedScanId
                                && selectedScan?.status.toUpperCase() === "COMPLETED" ? (
                                <ArchitectureGraph
                                    projectId={selectedProjectId}
                                    scanId={selectedScanId}
                                />
                            ) : (
                                <div className="empty-state">
                                    Select a completed scan to explore its graph.
                                </div>
                            )}
                        </section>
                    )}

                    {activeTab === "error-analysis" && (
                        <section className="card">
                            <div className="section-heading">
                                <div>
                                    <h2>Error Analysis</h2>
                                    <p className="muted">
                                        Inspect structural issues detected in a completed scan.
                                    </p>
                                </div>
                                <select
                                    value={selectedScanId}
                                    onChange={(event) => setSelectedScanId(event.target.value)}
                                    disabled={scans.length === 0}
                                    aria-label="Select scan for error analysis"
                                >
                                    <option value="">Select a scan</option>
                                    {scans.map((scan) => (
                                        <option key={scan.scanId} value={scan.scanId}>
                                            {scan.name || `Scan ${scan.scanId.substring(0, 8)}`} — {scan.status}
                                        </option>
                                    ))}
                                </select>
                            </div>

                            {selectedProjectId && selectedScanId
                                && selectedScan?.status.toUpperCase() === "COMPLETED" ? (
                                <div className="analysis-list">
                                    <details className="analysis-group" open>
                                        <summary>
                                            <span>Circular dependencies</span>
                                            <span
                                                className={`count-badge ${
                                                    (circularDeps?.scanId === selectedScanId
                                                        ? circularDeps.data.cycleCount
                                                        : 0) > 0
                                                        ? "badge-warning"
                                                        : "badge-success"
                                                }`}
                                            >
                                                {circularDeps?.scanId === selectedScanId
                                                    ? circularDeps.data.cycleCount
                                                    : "…"}
                                            </span>
                                        </summary>

                                        <div className="analysis-body">
                                            {circularDeps?.scanId !== selectedScanId ? (
                                                <p className="muted">Analyzing dependencies…</p>
                                            ) : circularDeps.data.cycleCount === 0 ? (
                                                <p className="muted">
                                                    No circular package dependencies detected.
                                                </p>
                                            ) : (
                                                <div className="analysis-cycles">
                                                    {circularDeps.data.cycles.map((cycle) => (
                                                        <div
                                                            key={cycle.packages.join("->")}
                                                            className="analysis-cycle"
                                                        >
                                                            <div className="cycle-header">
                                                                <p className="cycle-path mono">
                                                                    {cycle.packages.join(" → ")}
                                                                </p>
                                                                <span
                                                                    className={`count-badge ${
                                                                        cycle.runtimeRisk
                                                                            ? "badge-danger"
                                                                            : "badge-success"
                                                                    }`}
                                                                >
                                                                    {cycle.severityLabel}
                                                                </span>
                                                            </div>
                                                            <p className="cycle-explanation">
                                                                {cycle.explanation}
                                                            </p>
                                                        </div>
                                                    ))}
                                                </div>
                                            )}
                                        </div>
                                    </details>

                                    <details className="analysis-group">
                                        <summary>
                                            <span>Unreachable code</span>
                                            <span
                                                className={`count-badge ${
                                                    (unreachableCode?.scanId === selectedScanId
                                                        ? unreachableCode.data.unreachableCount
                                                        : 0) > 0
                                                        ? "badge-warning"
                                                        : "badge-success"
                                                }`}
                                            >
                                                {unreachableCode?.scanId === selectedScanId
                                                    ? unreachableCode.data.unreachableCount
                                                    : "…"}
                                            </span>
                                        </summary>

                                        <div className="analysis-body">
                                            {unreachableCode?.scanId !== selectedScanId ? (
                                                <p className="muted">Analyzing unreachable code…</p>
                                            ) : unreachableCode.data.unreachableCount === 0 ? (
                                                <p className="muted">
                                                    No unreachable methods detected.
                                                </p>
                                            ) : (
                                                <div className="analysis-cycles">
                                                    {unreachableCode.data.items.map((item, idx) => {
                                                        const lineLabel =
                                                            item.startLine == null
                                                                ? "Line unknown"
                                                                : item.endLine != null && item.endLine !== item.startLine
                                                                    ? `Lines ${item.startLine}–${item.endLine}`
                                                                    : `Line ${item.startLine}`;
                                                        return (
                                                            <div
                                                                key={`${item.className ?? ""}-${item.signature ?? item.methodName ?? idx}-${idx}`}
                                                                className="analysis-cycle"
                                                            >
                                                                <div className="cycle-header">
                                                                    <p className="cycle-path mono">
                                                                        {item.className || "UnknownClass"}.{item.methodName || "unknownMethod"}()
                                                                    </p>
                                                                    <span className="count-badge badge-warning">
                                                                        {lineLabel}
                                                                    </span>
                                                                </div>
                                                                {item.packageName && (
                                                                    <p className="cycle-explanation mono">
                                                                        {item.packageName}
                                                                    </p>
                                                                )}
                                                            </div>
                                                        );
                                                    })}
                                                </div>
                                            )}
                                        </div>
                                    </details>
                                </div>
                            ) : (
                                <div className="empty-state">
                                    Select a completed scan to view error analysis.
                                </div>
                            )}
                        </section>
                    )}

                    {activeTab === "exports" && (
                        <section className="card">
                            <div className="section-heading">
                                <div>
                                    <h2>Exports</h2>
                                    <p className="muted">
                                        Download architecture diagrams and structural reports for a completed scan.
                                    </p>
                                </div>
                                <select
                                    value={selectedScanId}
                                    onChange={(event) => setSelectedScanId(event.target.value)}
                                    disabled={scans.length === 0}
                                    aria-label="Select scan for export"
                                >
                                    <option value="">Select a scan</option>
                                    {scans.map((scan) => (
                                        <option key={scan.scanId} value={scan.scanId}>
                                            {scan.name || `Scan ${scan.scanId.substring(0, 8)}`} — {scan.status}
                                        </option>
                                    ))}
                                </select>
                            </div>

                            {selectedProjectId && selectedScanId
                                && selectedScan?.status.toUpperCase() === "COMPLETED" ? (
                                <div className="export-grid">
                                    <div className="export-card">
                                        <div>
                                            <h3>Mermaid Chart (.mmd)</h3>
                                            <p className="muted">
                                                Horizontally stacked architecture diagram with packages, types, inheritance, implementations, and package dependencies.
                                            </p>
                                        </div>

                                        <div className="export-actions">
                                            <button
                                                type="button"
                                                onClick={() => void exportMermaid()}
                                                disabled={exporting}
                                            >
                                                {exporting ? "Exporting…" : "Export to Mermaid chart"}
                                            </button>
                                        </div>
                                    </div>
                                </div>
                            ) : (
                                <div className="empty-state">
                                    Select a completed scan to export.
                                </div>
                            )}
                        </section>
                    )}
                </main>
            </div>

            {renameTarget && (
                <div className="modal-backdrop" role="presentation">
                    <form
                        className="modal"
                        role="dialog"
                        aria-modal="true"
                        onSubmit={submitRename}
                    >
                        <h2>{renameTarget.kind === "project" ? "Rename project" : "Rename scan"}</h2>
                        <label>
                            Name
                            <input
                                autoFocus
                                required
                                maxLength={100}
                                value={renameValue}
                                onChange={(event) => setRenameValue(event.target.value)}
                            />
                        </label>
                        <div className="modal-actions">
                            <button
                                type="button"
                                className="secondary-button"
                                onClick={cancelRename}
                                disabled={busy}
                            >
                                Cancel
                            </button>
                            <button type="submit" disabled={busy || !renameValue.trim()}>
                                {busy ? "Saving…" : "Save"}
                            </button>
                        </div>
                    </form>
                </div>
            )}
        </>
    );
}

export default App;
