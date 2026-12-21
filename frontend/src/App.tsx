import {useEffect, useState, type FormEvent} from "react";
import "./App.css";
import ArchitectureGraph from "./ArchitectureGraph";
import {
    deleteProject,
    deleteScan,
    renameProject,
    renameScan,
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

type Tab = "projects" | "scans" | "architecture";

type RenameTarget =
    | {kind: "project"; id: string}
    | {kind: "scan"; id: string};

async function api<T>(url: string, options?: RequestInit): Promise<T> {
    const response = await fetch(url, options);

    if (!response.ok) {
        const message = await response.text();
        throw new Error(message || `Request failed (${response.status})`);
    }

    return response.json() as Promise<T>;
}

function App() {
    const [projects, setProjects] = useState<Project[]>([]);
    const [selectedProjectId, setSelectedProjectId] = useState("");
    const [scans, setScans] = useState<Scan[]>([]);
    const [selectedScanId, setSelectedScanId] = useState("");

    const [projectName, setProjectName] = useState("");
    const [projectDescription, setProjectDescription] = useState("");
    const [zipFile, setZipFile] = useState<File | null>(null);

    const [busy, setBusy] = useState(false);
    const [error, setError] = useState("");
    const [activeTab, setActiveTab] = useState<Tab>("projects");
    const [renameTarget, setRenameTarget] = useState<RenameTarget | null>(null);
    const [renameValue, setRenameValue] = useState("");

    const selectedProject = projects.find(
        (project) => project.projectId === selectedProjectId,
    );
    const selectedScan = scans.find((scan) => scan.scanId === selectedScanId);

    async function loadProjects() {
        try {
            const result = await api<Project[]>("/api/projects");
            setProjects(result);

            setSelectedProjectId((current) => {
                if (current && result.some((project) => project.projectId === current)) {
                    return current;
                }
                return result[0]?.projectId ?? "";
            });
        } catch (e) {
            setError(e instanceof Error ? e.message : "Could not load projects");
        }
    }

    async function loadScans(projectId: string) {
        const result = await api<Scan[]>(
            `/api/projects/${encodeURIComponent(projectId)}/scans`,
        );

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
        void loadProjects();
        // Load once when the app starts.
        // eslint-disable-next-line react-hooks/exhaustive-deps
    }, []);

    useEffect(() => {
        setScans([]);
        setSelectedScanId("");

        if (!selectedProjectId) return;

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
    }, [selectedProjectId]);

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

        setError("");
        setBusy(true);

        try {
            const formData = new FormData();
            formData.append("file", zipFile);

            const result = await api<{scanId: string; status: string}>(
                `/api/projects/${encodeURIComponent(selectedProjectId)}/scans`,
                {method: "POST", body: formData},
            );

            await loadScans(selectedProjectId);
            setSelectedScanId(result.scanId);
            setActiveTab("architecture");
            event.currentTarget.reset();
            setZipFile(null);
        } catch (e) {
            setError(e instanceof Error ? e.message : "Could not upload ZIP");
        } finally {
            setBusy(false);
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

    return (
        <>
            <div className="app-shell">
                <aside className="drawer">
                    <div className="brand">
                        <strong>CodeArchify</strong>
                        <span>Java architecture explorer</span>
                    </div>

                    <label className="project-picker">
                        <span>Current project</span>
                        <select
                            value={selectedProjectId}
                            onChange={(event) => setSelectedProjectId(event.target.value)}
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
                            ["projects", "Project"],
                            ["scans", "Scan"],
                            ["architecture", "Architecture"],
                        ] as const).map(([tab, label]) => (
                            <button
                                key={tab}
                                type="button"
                                className={`nav-item ${activeTab === tab ? "active" : ""}`}
                                onClick={() => setActiveTab(tab)}
                            >
                                {label}
                            </button>
                        ))}
                    </nav>

                    <div className="drawer-footer">
                        {selectedProject ? selectedProject.name : "No project selected"}
                    </div>
                </aside>

                <main className="main-content">
                    <header className="page-header">
                        <div>
                            <p className="eyebrow">CODE ARCHITECTURE INTELLIGENCE</p>
                            <h1>
                                {activeTab === "projects" && "Projects"}
                                {activeTab === "scans" && "Source scans"}
                                {activeTab === "architecture" && "Architecture"}
                            </h1>
                            <p>
                                {selectedProject
                                    ? `Project: ${selectedProject.name}`
                                    : "Select or create a project to get started."}
                            </p>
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
                                                        <small className="mono">{scan.scanId}</small>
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
