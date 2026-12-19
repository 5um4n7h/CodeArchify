import {useEffect, useState, type FormEvent} from "react";
import "./App.css";
import ArchitectureGraph from "./ArchitectureGraph";

type Project = {
    projectId: string;
    name: string;
    description: string | null;
    createdAt: string;
};

type Scan = {
    scanId: string;
    status: string;
    startedAt: string | null;
    completedAt: string | null;
    parsedFileCount: number | null;
    errorMessage: string | null;
};


type Tab = "projects" | "scans" | "architecture";

async function api<T>(url: string, options?: RequestInit): Promise<T> {
    const response = await fetch(url, options);

    if (!response.ok) {
        const message = await response.text();
        throw new Error(message || `Request failed (${response.status})`);
    }

    return response.json() as Promise<T>;
}

function packageMermaid(
    pkg: Diagram["packages"][number],
    packageIndex: number,
) {
    const escapeLabel = (label: string) =>
        label.replace(/&/g, "&amp;").replace(/"/g, "#quot;").replace(/[\r\n]/g, " ");

    const packageNode = `p${packageIndex}`;
    let source =
        `flowchart TB\n` +
        `  ${packageNode}["${escapeLabel(pkg.packageName)}"]\n`;

    pkg.types.forEach((type, typeIndex) => {
        const typeNode = `t${packageIndex}_${typeIndex}`;
        const label = type.kind ? `${type.name} (${type.kind.toLowerCase()})` : type.name;

        source +=
            `  ${typeNode}["${escapeLabel(label)}"]\n` +
            `  ${packageNode} --> ${typeNode}\n`;
    });

    return source;
}

function App() {
    const [projects, setProjects] = useState<Project[]>([]);
    const [selectedProjectId, setSelectedProjectId] = useState("");
    const [scans, setScans] = useState<Scan[]>([]);
    const [selectedScanId, setSelectedScanId] = useState("");
    const [diagram, setDiagram] = useState<Diagram | null>(null);

    const [projectName, setProjectName] = useState("");
    const [projectDescription, setProjectDescription] = useState("");
    const [zipFile, setZipFile] = useState<File | null>(null);

    const [busy, setBusy] = useState(false);
    const [error, setError] = useState("");

    const selectedScan = scans.find((scan) => scan.scanId === selectedScanId);

    const [activeTab, setActiveTab] = useState<Tab>("projects");

    const selectedProject = projects.find(
        (project) => project.projectId === selectedProjectId,
    );


    async function loadProjects() {
        try {
            const result = await api<Project[]>("/api/projects");
            setProjects(result);

            if (result.length > 0 && !selectedProjectId) {
                setSelectedProjectId(result[0].projectId);
            }
        } catch (e) {
            setError(e instanceof Error ? e.message : "Could not load projects");
        }
    }

    async function loadScans(projectId: string) {
        const result = await api<Scan[]>(
            `/api/projects/${encodeURIComponent(projectId)}/scans`,
        );

        setScans(result);

        const latestCompleted = result.find(
            (scan) => scan.status.toUpperCase() === "COMPLETED",
        );

        setSelectedScanId((current) => {
            if (current && result.some((scan) => scan.scanId === current)) {
                return current;
            }

            return latestCompleted?.scanId ?? result[0]?.scanId ?? "";
        });
    }

    useEffect(() => {
        void loadProjects();
        // Load once when the app starts.
        // eslint-disable-next-line react-hooks/exhaustive-deps
    }, []);

    useEffect(() => {
        setDiagram(null);
        setScans([]);
        setSelectedScanId("");

        if (!selectedProjectId) return;

        let cancelled = false;

        api<Scan[]>(`/api/projects/${encodeURIComponent(selectedProjectId)}/scans`)
            .then((result) => {
                if (cancelled) return;

                setScans(result);
                const completed = result.find(
                    (scan) => scan.status.toUpperCase() === "COMPLETED",
                );
                setSelectedScanId(completed?.scanId ?? result[0]?.scanId ?? "");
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

    useEffect(() => {
        setDiagram(null);

        if (
            !selectedProjectId ||
            !selectedScanId ||
            selectedScan?.status.toUpperCase() !== "COMPLETED"
        ) {
            return;
        }

        let cancelled = false;

        api<Diagram>(
            `/api/projects/${encodeURIComponent(selectedProjectId)}` +
            `/scans/${encodeURIComponent(selectedScanId)}/diagrams/architecture`,
        )
            .then((result) => {
                if (!cancelled) setDiagram(result);
            })
            .catch((e: unknown) => {
                if (!cancelled) {
                    setError(e instanceof Error ? e.message : "Could not load diagram");
                }
            });

        return () => {
            cancelled = true;
        };
    }, [selectedProjectId, selectedScanId, selectedScan?.status]);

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

            const result = await api<{ scanId: string; status: string }>(
                `/api/projects/${encodeURIComponent(selectedProjectId)}/scans`,
                {method: "POST", body: formData},
            );

            const updatedScans = await api<Scan[]>(
                `/api/projects/${encodeURIComponent(selectedProjectId)}/scans`,
            );

            setScans(updatedScans);
            setSelectedScanId(result.scanId);
            setActiveTab("architecture");
            event.currentTarget.reset();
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

                {error && (
                    <div className="error-banner" role="alert">
                        {error}
                    </div>
                )}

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
                            <h2>Project details</h2>

                            {selectedProject ? (
                                <dl className="details-list">
                                    <dt>Name</dt>
                                    <dd>{selectedProject.name}</dd>

                                    <dt>Description</dt>
                                    <dd>{selectedProject.description || "No description"}</dd>

                                    <dt>Project ID</dt>
                                    <dd className="mono">{selectedProject.projectId}</dd>

                                    <dt>Created</dt>
                                    <dd>{new Date(selectedProject.createdAt).toLocaleString()}</dd>
                                </dl>
                            ) : (
                                <p className="muted">
                                    Create a project or select one from the drawer.
                                </p>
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
                                        onChange={(event) =>
                                            setZipFile(event.target.files?.[0] ?? null)
                                        }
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
                                        <button
                                            key={scan.scanId}
                                            type="button"
                                            className={`scan-row ${
                                                selectedScanId === scan.scanId ? "selected" : ""
                                            }`}
                                            onClick={() => setSelectedScanId(scan.scanId)}
                                        >
                    <span>
                      <strong>{scan.status}</strong>
                      <small className="mono">{scan.scanId}</small>
                    </span>
                                            <span className="muted">
                      {scan.parsedFileCount ?? 0} files
                    </span>
                                        </button>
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
                                <p className="muted">
                                    Choose a completed scan to view its package and type structure.
                                </p>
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
                                        {scan.status} — {scan.scanId}
                                    </option>
                                ))}
                            </select>
                        </div>

                        {selectedScan && (
                            <p className="scan-summary">
                                Status: <strong>{selectedScan.status}</strong>
                                {selectedScan.parsedFileCount != null &&
                                    ` · ${selectedScan.parsedFileCount} Java files`}
                            </p>
                        )}

                        {selectedProjectId && selectedScanId &&
                        selectedScan?.status.toUpperCase() === "COMPLETED" ? (
                            <ArchitectureGraph
                                projectId={selectedProjectId}
                                scanId={selectedScanId}
                            />
                        ) : (
                            <div className="empty-state">
                                Select a completed scan to explore its graph.
                            </div>
                        )}

                        {selectedScan?.errorMessage && (
                            <p className="error-text">{selectedScan.errorMessage}</p>
                        )}
                    </section>
                )}
            </main>
        </div>
    );
}

export default App;