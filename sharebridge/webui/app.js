let currentSortColumn = "name";
let currentSortAsc = true;
let currentTypeFilter = "all";

function setTypeFilter(type) {
  currentTypeFilter = type;
  document.querySelectorAll(".filter-pill").forEach(p => {
    if (p.getAttribute("data-filter") === type) {
      p.classList.add("active");
    } else {
      p.classList.remove("active");
    }
  });
  filterFiles();
}

function sortTable(column) {
  if (currentSortColumn === column) {
    currentSortAsc = !currentSortAsc;
  } else {
    currentSortColumn = column;
    currentSortAsc = (column === "name");
  }
  applyCurrentSortAndFilter();
}

function updateSortIndicators() {
  ["name", "size", "date"].forEach(col => {
    const ind = document.getElementById("sort-" + col + "-indicator");
    if (ind) {
      if (currentSortColumn === col) {
        ind.textContent = currentSortAsc ? "▲" : "▼";
        ind.style.opacity = "1";
      } else {
        ind.textContent = "";
        ind.style.opacity = "0";
      }
    }
  });
}

function applyCurrentSortAndFilter() {
  updateSortIndicators();
  const tbody = document.getElementById("file-table-body");
  if (!tbody) return;
  const parentRow = tbody.querySelector(".parent-row");
  const rows = Array.from(tbody.querySelectorAll(".file-row"));

  rows.sort((a, b) => {
    const aIsDir = a.getAttribute("data-isdir") === "1";
    const bIsDir = b.getAttribute("data-isdir") === "1";
    if (aIsDir !== bIsDir) {
      return aIsDir ? -1 : 1;
    }
    let res = 0;
    if (currentSortColumn === "size") {
      const aSize = parseInt(a.getAttribute("data-size") || "0", 10);
      const bSize = parseInt(b.getAttribute("data-size") || "0", 10);
      res = aSize - bSize;
    } else if (currentSortColumn === "date") {
      const aTime = parseInt(a.getAttribute("data-time") || "0", 10);
      const bTime = parseInt(b.getAttribute("data-time") || "0", 10);
      res = aTime - bTime;
    } else {
      const aName = (a.getAttribute("data-name") || "").toLowerCase();
      const bName = (b.getAttribute("data-name") || "").toLowerCase();
      res = aName.localeCompare(bName);
    }
    return currentSortAsc ? res : -res;
  });

  rows.forEach(r => tbody.appendChild(r));
  if (parentRow && tbody.firstChild !== parentRow) {
    tbody.insertBefore(parentRow, tbody.firstChild);
  }
  filterFiles();
}

function filterFiles() {
  const input = document.getElementById("filter-input");
  const query = input ? input.value.toLowerCase().trim() : "";
  const rows = document.querySelectorAll(".file-row");
  rows.forEach(row => {
    const name = (row.getAttribute("data-name") || "").toLowerCase();
    const isDir = row.getAttribute("data-isdir") === "1";
    const type = row.getAttribute("data-type") || "";

    const matchQuery = !query || name.includes(query);
    let matchType = true;
    if (currentTypeFilter !== "all") {
      if (currentTypeFilter === "folder") {
        matchType = isDir;
      } else {
        matchType = !isDir && (type === currentTypeFilter);
      }
    }

    if (matchQuery && matchType) {
      row.style.display = "";
    } else {
      row.style.display = "none";
    }
  });
}

function showMkdirModal() {
  const modal = document.getElementById("mkdir-modal");
  if (!modal) return;
  modal.classList.add("show");
  const input = document.getElementById("mkdir-name");
  input.value = "";
  setTimeout(() => input.focus(), 50);
}
function hideMkdirModal() {
  const modal = document.getElementById("mkdir-modal");
  if (modal) modal.classList.remove("show");
}

function showProgressModal(count) {
  const modal = document.getElementById("progress-modal");
  const text = document.getElementById("progress-text");
  const bar = document.getElementById("progress-bar");
  if (bar) bar.style.width = "0%";
  if (text) text.innerText = "Uploading " + count + " file(s)... 0%";
  if (modal) modal.classList.add("show");
}
function updateProgress(percent, msg) {
  const bar = document.getElementById("progress-bar");
  const text = document.getElementById("progress-text");
  if (bar) bar.style.width = percent + "%";
  if (text && msg) text.innerText = msg;
}
function hideProgressModal() {
  const modal = document.getElementById("progress-modal");
  if (modal) modal.classList.remove("show");
}

function escapeHtml(str) {
  if (!str) return "";
  return String(str)
    .replace(/&/g, "&amp;")
    .replace(/</g, "&lt;")
    .replace(/>/g, "&gt;")
    .replace(/"/g, "&quot;")
    .replace(/'/g, "&#39;");
}

function formatBytes(bytes) {
  if (bytes === 0) return "0 B";
  const k = 1024;
  const sizes = ["B", "KB", "MB", "GB", "TB"];
  const i = Math.floor(Math.log(bytes) / Math.log(k));
  return parseFloat((bytes / Math.pow(k, i)).toFixed(1)) + " " + sizes[i];
}

// Global Transfer Manager State & Persistence (with Resumable Upload & Download engines)
let transfers = [];
let transferIdCounter = Date.now();
const activeDownloads = new Map(); // id -> download controller state
const activeUploads = new Map();   // id -> upload controller state
const UPLOAD_CHUNK_SIZE = 2 * 1024 * 1024; // 2 MB chunks for smooth pause/resume

function saveTransfers() {
  try {
    const list = transfers.slice(-35).map(t => ({
      id: t.id,
      name: t.name,
      type: t.type,
      progress: t.progress,
      status: t.status,
      metaText: t.metaText,
      speed: t.speed,
      fileUrl: t.fileUrl || "",
      timestamp: t.timestamp || Date.now()
    }));
    localStorage.setItem("goshare_transfers", JSON.stringify(list));
  } catch (_) {}
}

function loadTransfers() {
  try {
    const raw = localStorage.getItem("goshare_transfers");
    if (raw) {
      transfers = JSON.parse(raw);
      transfers.forEach(t => {
        if (t.status === "running") {
          t.status = "interrupted";
          t.metaText = "Interrupted";
        }
      });
      renderTransfers();
    }
  } catch (_) {}
}

function toggleSidebarCollapse() {
  const sidebar = document.getElementById("transfer-sidebar");
  const resizer = document.getElementById("transfer-resizer");
  if (!sidebar) return;
  const isCollapsed = sidebar.classList.toggle("collapsed");
  if (resizer) {
    if (isCollapsed) resizer.classList.add("hidden");
    else resizer.classList.remove("hidden");
  }
  try {
    localStorage.setItem("goshare_sidebar_collapsed", isCollapsed ? "1" : "0");
  } catch (_) {}
}

function initSidebarResizer() {
  const resizer = document.getElementById("transfer-resizer");
  const sidebar = document.getElementById("transfer-sidebar");
  if (!resizer || !sidebar) return;

  try {
    const isCollapsed = localStorage.getItem("goshare_sidebar_collapsed");
    if (isCollapsed === "1" || (isCollapsed === null && window.innerWidth <= 900)) {
      sidebar.classList.add("collapsed");
      if (resizer) resizer.classList.add("hidden");
    }
  } catch (_) {}

  try {
    const savedW = localStorage.getItem("goshare_sidebar_width");
    if (savedW && window.innerWidth > 900) {
      const w = parseInt(savedW, 10);
      if (w >= 260 && w <= Math.min(900, window.innerWidth - 260)) {
        sidebar.style.width = w + "px";
      }
    }
  } catch (_) {}

  let isDragging = false;
  let startX = 0;
  let startW = 0;

  resizer.addEventListener("mousedown", (e) => {
    if (sidebar.classList.contains("collapsed")) return;
    isDragging = true;
    startX = e.clientX;
    startW = sidebar.getBoundingClientRect().width;
    resizer.classList.add("is-resizing");
    document.body.style.cursor = "col-resize";
    document.body.style.userSelect = "none";
  });

  document.addEventListener("mousemove", (e) => {
    if (!isDragging) return;
    const delta = startX - e.clientX;
    let newW = startW + delta;
    const minW = 260;
    const maxW = Math.min(900, window.innerWidth - 260);
    if (newW < minW) newW = minW;
    if (newW > maxW) newW = maxW;
    sidebar.style.width = newW + "px";
  });

  document.addEventListener("mouseup", () => {
    if (!isDragging) return;
    isDragging = false;
    resizer.classList.remove("is-resizing");
    document.body.style.cursor = "";
    document.body.style.userSelect = "";
    try {
      const finalW = parseInt(sidebar.style.width, 10);
      if (finalW) localStorage.setItem("goshare_sidebar_width", finalW);
    } catch (_) {}
  });
}

function renderTransfers() {
  const list = document.getElementById("transfer-list");
  const summaryCount = document.getElementById("transfer-summary-count");
  const summarySpeed = document.getElementById("transfer-summary-speed");
  const miniBadge = document.getElementById("transfer-mini-badge");
  const fabBadge = document.getElementById("transfer-fab-badge");
  const fab = document.getElementById("transfer-fab");

  const activeList = transfers.filter(t => t.status === "running");
  const activeCount = activeList.length;

  if (miniBadge) {
    if (activeCount > 0) {
      miniBadge.style.display = "inline-block";
      miniBadge.innerText = activeCount;
    } else {
      miniBadge.style.display = "none";
    }
  }

  if (fabBadge) {
    if (activeCount > 0) {
      fabBadge.style.display = "inline-block";
      fabBadge.innerText = activeCount;
    } else {
      fabBadge.style.display = "none";
    }
  }

  if (fab) {
    if (activeCount > 0) {
      fab.classList.add("has-active");
    } else {
      fab.classList.remove("has-active");
    }
  }

  if (summaryCount) {
    summaryCount.innerText = transfers.length + " item" + (transfers.length === 1 ? "" : "s") + (activeCount > 0 ? " (" + activeCount + " active)" : "");
  }

  if (summarySpeed) {
    const speeds = activeList.map(t => t.speed).filter(s => !!s);
    if (activeCount > 0) {
      summarySpeed.innerText = speeds.length > 0 ? speeds.join(", ") : "Transferring...";
    } else if (transfers.length > 0) {
      summarySpeed.innerText = "All completed";
    } else {
      summarySpeed.innerText = "Idle";
    }
  }

  if (!list) return;

  if (transfers.length === 0) {
    list.innerHTML = '<div class="transfer-empty" id="transfer-empty">' +
      '<svg class="svg-icon" style="width:32px; height:32px;" viewBox="0 0 24 24"><polyline points="22 12 18 12 15 21 9 3 6 12 2 12"/></svg>' +
      '<span style="font-weight:600; color:var(--text-muted);">No Transfers Yet</span>' +
      '<span style="font-size:11px;">Upload or download files to track real-time progress here.</span>' +
    '</div>';
    return;
  }

  let html = "";
  for (let i = transfers.length - 1; i >= 0; i--) {
    const t = transfers[i];
    let badgeClass = "badge-download";
    let badgeLabel = "DOWNLOAD";
    if (t.type === "upload") {
      badgeClass = "badge-upload";
      badgeLabel = "UPLOAD";
    } else if (t.status === "browser") {
      badgeClass = "badge-browser";
      badgeLabel = "BROWSER";
    }

    let statusColor = "var(--text-dim)";
    if (t.status === "running") statusColor = "var(--accent)";
    else if (t.status === "paused") statusColor = "#d29922";
    else if (t.status === "failed" || t.status === "interrupted") statusColor = "var(--danger)";
    else if (t.status === "complete") statusColor = "var(--text-muted)";
    else if (t.status === "browser") statusColor = "#d29922";

    const isIndeterminate = t.progress === -1;
    const fillClass = (isIndeterminate && t.status === "running") ? "transfer-progress-fill indeterminate" : "transfer-progress-fill";
    let fillStyle = isIndeterminate ? "" : "width: " + Math.max(0, t.progress) + "%;";
    if (t.status === 'failed' || t.status === 'interrupted') {
      fillStyle += " background: var(--danger);";
    } else if (t.status === 'paused') {
      fillStyle += " background: #d29922;";
    }

    let progressLabel = "";
    if (t.speed) {
      progressLabel = t.speed;
    } else if (t.status === "complete") {
      progressLabel = "100%";
    } else if (t.status === "paused") {
      progressLabel = "Paused";
    } else if (t.status === "browser") {
      progressLabel = "Browser managed";
    } else if (t.progress >= 0) {
      progressLabel = t.progress + "%";
    }

    let actionBtns = "";
    const hasLiveDl = activeDownloads.has(t.id);
    const hasLiveUl = activeUploads.has(t.id);
    if (t.status === "running" && (hasLiveDl || hasLiveUl)) {
      actionBtns += '<button type="button" class="transfer-act-btn" onclick="pauseTransfer(' + t.id + ')" title="Pause">Pause</button>';
      actionBtns += '<button type="button" class="transfer-act-btn danger" onclick="cancelTransfer(' + t.id + ')" title="Cancel">Cancel</button>';
    } else if ((t.status === "paused" || t.status === "interrupted" || t.status === "failed") && (hasLiveDl || hasLiveUl || t.fileUrl)) {
      const canResume = hasLiveUl || (hasLiveDl && activeDownloads.get(t.id).supportsRange) || (t.type === "download" && !!t.fileUrl && !t.fileUrl.includes("action=zip"));
      if (canResume) {
        actionBtns += '<button type="button" class="transfer-act-btn" onclick="resumeTransfer(' + t.id + ')" title="Resume">Resume</button>';
      } else if (t.type === "download" && t.fileUrl) {
        actionBtns += '<button type="button" class="transfer-act-btn" onclick="resumeTransfer(' + t.id + ')" title="Retry">Retry</button>';
      }
      actionBtns += '<button type="button" class="transfer-act-btn danger" onclick="cancelTransfer(' + t.id + ')" title="Dismiss">✕</button>';
    }

    html += '<div class="transfer-item">' +
      '<div class="transfer-item-row">' +
        '<span class="transfer-item-name" title="' + escapeHtml(t.name) + '">' + escapeHtml(t.name) + '</span>' +
        '<span class="transfer-item-badge ' + badgeClass + '">' + badgeLabel + '</span>' +
      '</div>' +
      '<div class="transfer-progress-bg">' +
        '<div class="' + fillClass + '" style="' + fillStyle + '"></div>' +
      '</div>' +
      '<div class="transfer-item-meta">' +
        '<span style="color: ' + statusColor + ';">' + escapeHtml(t.metaText) + '</span>' +
        (actionBtns ? '<span class="transfer-actions">' + actionBtns + '</span>' : '') +
        '<span>' + escapeHtml(progressLabel) + '</span>' +
      '</div>' +
    '</div>';
  }
  list.innerHTML = html;
}

function clearCompletedTransfers() {
  transfers = transfers.filter(t => t.status === "running");
  saveTransfers();
  renderTransfers();
}

function trackDownload(name, url) {
  const id = transferIdCounter++;
  const item = {
    id: id,
    name: name,
    type: "download",
    progress: -1, // Indeterminate progress: DO NOT show fake 100%!
    status: "browser",
    metaText: "Downloading in browser download manager",
    speed: "",
    timestamp: Date.now()
  };
  transfers.push(item);
  saveTransfers();
  renderTransfers();
  showToast("Download started in browser: " + name);
}

function downloadCurrentFolderZip() {
  closeAllMenus();
  const currentPath = window.location.pathname;
  const cleanName = currentPath.replace(/[\/\\]/g, '_').replace(/^_+/, '').replace(/_+$/, '') || 'folder';
  downloadFileWithProgress(currentPath + (currentPath.includes('?') ? '&' : '?') + 'action=zip', cleanName + '.zip');
}

// Downloads file/zip with REAL streaming chunk progress, HTTP Range pause/resume, and direct disk write
async function downloadFileWithProgress(fileUrl, fileName) {
  closeAllMenus();
  const sidebar = document.getElementById("transfer-sidebar");
  const resizer = document.getElementById("transfer-resizer");
  if (sidebar) sidebar.classList.remove("collapsed");
  if (resizer) resizer.classList.remove("hidden");

  const transferId = transferIdCounter++;
  const tItem = {
    id: transferId,
    name: fileName,
    type: "download",
    progress: 0,
    status: "running",
    metaText: "Connecting...",
    speed: "",
    fileUrl: fileUrl,
    timestamp: Date.now()
  };
  const dlState = {
    id: transferId,
    fileUrl: fileUrl,
    fileName: fileName,
    abortCtrl: null,
    reader: null,
    receivedBytes: 0,
    totalBytes: 0,
    supportsRange: !fileUrl.includes("action=zip"),
    chunks: [],
    fileHandle: null,
    writable: null,
    mimeType: "application/octet-stream",
    paused: false,
    cancelled: false
  };
  activeDownloads.set(transferId, dlState);
  transfers.push(tItem);
  saveTransfers();
  renderTransfers();
  await runDownloadLoop(tItem, dlState);
}

async function runDownloadLoop(tItem, dlState) {
  dlState.paused = false;
  dlState.abortCtrl = new AbortController();
  tItem.status = "running";
  tItem.metaText = dlState.receivedBytes > 0 ? "Resuming from " + formatBytes(dlState.receivedBytes) + "..." : "Connecting...";
  renderTransfers();

  try {
    const headers = {};
    if (dlState.receivedBytes > 0 && dlState.supportsRange) {
      headers["Range"] = "bytes=" + dlState.receivedBytes + "-";
    }
    const resp = await fetch(dlState.fileUrl, { headers: headers, signal: dlState.abortCtrl.signal });
    if (!resp.ok && resp.status !== 206) throw new Error("HTTP " + resp.status);

    if (dlState.receivedBytes > 0 && resp.status !== 206) {
      // Server returned full 200 instead of 206 (e.g. dynamic ZIP stream) -> restart from 0
      dlState.receivedBytes = 0;
      dlState.chunks = [];
      if (dlState.writable && dlState.writable.seek) {
        try { await dlState.writable.seek(0); } catch (_) {}
      }
    }

    const acceptRanges = (resp.headers.get("accept-ranges") || "").toLowerCase();
    if (acceptRanges === "bytes") dlState.supportsRange = true;
    if (resp.status === 206) {
      const cr = resp.headers.get("content-range") || "";
      const slashIdx = cr.lastIndexOf("/");
      if (slashIdx !== -1) {
        const parsedTotal = parseInt(cr.slice(slashIdx + 1), 10);
        if (!isNaN(parsedTotal) && parsedTotal > 0) dlState.totalBytes = parsedTotal;
      }
    } else {
      const cl = parseInt(resp.headers.get("content-length") || "0", 10);
      if (cl > 0) dlState.totalBytes = cl;
    }
    dlState.mimeType = resp.headers.get("content-type") || dlState.mimeType;

    const reader = resp.body && resp.body.getReader ? resp.body.getReader() : null;
    dlState.reader = reader;

    if (!reader) {
      const blob = await resp.blob();
      saveBlob(blob, dlState.fileName);
      tItem.progress = 100;
      tItem.status = "complete";
      tItem.metaText = "Completed (" + formatBytes(blob.size) + ")";
      tItem.speed = "";
      activeDownloads.delete(dlState.id);
      saveTransfers();
      renderTransfers();
      return;
    }

    if (!dlState.writable && !dlState.fileHandle && window.showSaveFilePicker && dlState.totalBytes > 80 * 1024 * 1024) {
      try {
        dlState.fileHandle = await window.showSaveFilePicker({ suggestedName: dlState.fileName });
        dlState.writable = await dlState.fileHandle.createWritable();
        dlState.chunks = null;
      } catch (e) {
        if (e.name === "AbortError") {
          reader.cancel();
          tItem.status = "failed";
          tItem.metaText = "Cancelled by user";
          activeDownloads.delete(dlState.id);
          saveTransfers();
          renderTransfers();
          return;
        }
      }
    }

    let lastTime = Date.now();
    let lastBytes = dlState.receivedBytes;

    while (true) {
      const { done, value } = await reader.read();
      if (done) break;

      if (dlState.writable) {
        await dlState.writable.write(value);
      } else {
        dlState.chunks.push(value);
      }
      dlState.receivedBytes += value.length;

      const now = Date.now();
      const timeDiff = (now - lastTime) / 1000;
      if (timeDiff >= 0.35) {
        const bytesDiff = dlState.receivedBytes - lastBytes;
        const speedMB = (bytesDiff / (1024 * 1024)) / timeDiff;
        tItem.speed = speedMB > 0.05 ? speedMB.toFixed(2) + " MB/s" : (bytesDiff / 1024 / timeDiff).toFixed(0) + " KB/s";
        lastTime = now;
        lastBytes = dlState.receivedBytes;
      }

      if (dlState.totalBytes > 0) {
        tItem.progress = Math.min(99, Math.round((dlState.receivedBytes / dlState.totalBytes) * 100));
        tItem.metaText = formatBytes(dlState.receivedBytes) + " / " + formatBytes(dlState.totalBytes);
      } else {
        tItem.progress = -1;
        tItem.metaText = formatBytes(dlState.receivedBytes) + " downloaded";
      }
      renderTransfers();
    }

    if (dlState.writable) {
      await dlState.writable.close();
      dlState.writable = null;
    } else {
      const blob = new Blob(dlState.chunks, { type: dlState.mimeType });
      saveBlob(blob, dlState.fileName);
    }

    tItem.progress = 100;
    tItem.status = "complete";
    tItem.metaText = "Completed (" + formatBytes(dlState.receivedBytes) + ")";
    tItem.speed = "";
    activeDownloads.delete(dlState.id);
    saveTransfers();
    renderTransfers();
  } catch (err) {
    if (dlState.cancelled) {
      if (dlState.writable) {
        try { await dlState.writable.abort(); } catch (_) {}
        dlState.writable = null;
      }
      activeDownloads.delete(dlState.id);
      saveTransfers();
      renderTransfers();
      return;
    }
    if (dlState.paused || (err && err.name === "AbortError")) {
      tItem.status = "paused";
      tItem.speed = "";
      tItem.metaText = "Paused at " + formatBytes(dlState.receivedBytes) + (dlState.totalBytes > 0 ? " / " + formatBytes(dlState.totalBytes) : "");
      saveTransfers();
      renderTransfers();
      return;
    }
    console.error("Download error:", err);
    tItem.status = dlState.receivedBytes > 0 && dlState.supportsRange ? "interrupted" : "failed";
    tItem.metaText = dlState.receivedBytes > 0 && dlState.supportsRange
      ? "Interrupted at " + formatBytes(dlState.receivedBytes)
      : "Download failed";
    tItem.speed = "";
    saveTransfers();
    renderTransfers();
  }
}

function pauseTransfer(id) {
  const dl = activeDownloads.get(id);
  if (dl) {
    dl.paused = true;
    if (dl.abortCtrl) dl.abortCtrl.abort();
    return;
  }
  const ul = activeUploads.get(id);
  if (ul) {
    ul.paused = true;
    if (ul.xhr) ul.xhr.abort();
    const tItem = transfers.find(t => t.id === id);
    if (tItem) {
      tItem.status = "paused";
      tItem.speed = "";
      tItem.metaText = "Paused at " + formatBytes(ul.offset) + " / " + formatBytes(ul.total);
      saveTransfers();
      renderTransfers();
    }
  }
}

async function resumeTransfer(id) {
  const tItem = transfers.find(t => t.id === id);
  if (!tItem) return;

  const dl = activeDownloads.get(id);
  if (dl) {
    await runDownloadLoop(tItem, dl);
    return;
  }

  const ul = activeUploads.get(id);
  if (ul) {
    await resumeChunkedUpload(tItem, ul);
    return;
  }

  if (tItem.type === "download" && tItem.fileUrl) {
    const dlState = {
      id: tItem.id,
      fileUrl: tItem.fileUrl,
      fileName: tItem.name,
      abortCtrl: null,
      reader: null,
      receivedBytes: 0,
      totalBytes: 0,
      supportsRange: !tItem.fileUrl.includes("action=zip"),
      chunks: [],
      fileHandle: null,
      writable: null,
      mimeType: "application/octet-stream",
      paused: false,
      cancelled: false
    };
    activeDownloads.set(tItem.id, dlState);
    await runDownloadLoop(tItem, dlState);
  }
}

async function cancelTransfer(id) {
  const dl = activeDownloads.get(id);
  if (dl) {
    dl.cancelled = true;
    if (dl.abortCtrl) dl.abortCtrl.abort();
    activeDownloads.delete(id);
  }
  const ul = activeUploads.get(id);
  if (ul) {
    ul.cancelled = true;
    if (ul.xhr) ul.xhr.abort();
    activeUploads.delete(id);
    try {
      const cancelUrl = ul.baseDir + (ul.baseDir.includes("?") ? "&" : "?") + "action=upload_cancel&path=" + encodeURIComponent(ul.relPath);
      await fetch(cancelUrl, { method: "POST" });
    } catch (_) {}
  }
  transfers = transfers.filter(t => t.id !== id);
  saveTransfers();
  renderTransfers();
}

function saveBlob(blob, fileName) {
  const blobUrl = URL.createObjectURL(blob);
  const a = document.createElement("a");
  a.href = blobUrl;
  a.download = fileName;
  document.body.appendChild(a);
  a.click();
  document.body.removeChild(a);
  setTimeout(() => URL.revokeObjectURL(blobUrl), 15000);
}

async function loadDirectory(urlPath, pushState) {
  if (!urlPath) urlPath = "/";
  try {
    const reqUrl = urlPath + (urlPath.includes("?") ? "&" : "?") + "ajax=1";
    const resp = await fetch(reqUrl, {
      headers: { "X-Requested-With": "XMLHttpRequest", "Accept": "application/json" }
    });
    if (!resp.ok) throw new Error("HTTP " + resp.status);
    const data = await resp.json();

    // Update breadcrumbs
    const bcNav = document.getElementById("breadcrumb-nav");
    if (bcNav && data.breadcrumbs) {
      let bcHtml = "";
      data.breadcrumbs.forEach((b, idx) => {
        const isLast = idx === data.breadcrumbs.length - 1;
        if (idx > 0) {
          bcHtml += '<span class="breadcrumb-separator">/</span>';
        }
        if (isLast) {
          bcHtml += '<span class="breadcrumb-current">' + escapeHtml(b.name) + '</span>';
        } else {
          bcHtml += '<a class="breadcrumb-link" href="' + escapeHtml(b.url) + '" onclick="navigateFolder(this.getAttribute(\'href\'), event)">' + escapeHtml(b.name) + '</a>';
        }
      });
      bcNav.innerHTML = bcHtml;
    }

    // Update current folder download menu
    const zipBtn = document.getElementById("current-folder-zip");
    if (zipBtn) {
      zipBtn.setAttribute("onclick", "downloadCurrentFolderZip()");
    }
    const oneByOneBtn = document.getElementById("current-folder-one-by-one");
    if (oneByOneBtn) {
      oneByOneBtn.setAttribute("onclick", "downloadFolderFilesOneByOne('" + escapeHtml(data.currentPath) + "')");
    }

    // Update file table
    const tbody = document.getElementById("file-table-body");
    if (tbody) {
      let rowsHtml = "";
      if (data.hasParent && data.parentUrl) {
        rowsHtml += '<tr class="parent-row" data-name="..">' +
          '<td class="col-name">' +
            '<div class="file-name-cell">' +
              '<svg class="file-icon icon-folder" viewBox="0 0 24 24"><path d="M19 12H5M12 19l-7-7 7-7"/></svg>' +
              '<a class="parent-link" href="' + escapeHtml(data.parentUrl) + '" onclick="navigateFolder(this.getAttribute(\'href\'), event)">Back</a>' +
            '</div>' +
          '</td>' +
          '<td class="col-size">-</td>' +
          '<td class="col-date">-</td>' +
          '<td class="col-actions"></td>' +
        '</tr>';
      }

      if (data.items && data.items.length > 0) {
        data.items.forEach(item => {
          rowsHtml += renderRowHtml(item, data.readOnly);
        });
      } else if (!data.hasParent) {
        rowsHtml += '<tr><td colspan="4"><div class="empty-state">' +
          '<svg class="svg-icon" style="width:36px; height:36px; stroke: var(--text-dim);" viewBox="0 0 24 24"><path d="M22 19a2 2 0 0 1-2 2H4a2 2 0 0 1-2-2V5a2 2 0 0 1 2-2h5l2 3h9a2 2 0 0 1 2 2z"/></svg>' +
          '<p>This directory is empty.</p>' +
          (!data.readOnly ? '<p style="font-size: 12px; color: var(--text-dim);">Drop files here or click Upload above.</p>' : '') +
          '</div></td></tr>';
      }
      tbody.innerHTML = rowsHtml;
    }

    // Reset filter
    const filterInput = document.getElementById("filter-input");
    if (filterInput) filterInput.value = "";
    applyCurrentSortAndFilter();

    // Update browser URL & Title
    if (pushState) {
      window.history.pushState({ path: data.currentPath }, "", data.currentPath);
    }
    document.title = "GoShare \u2014 " + data.currentPath;
  } catch (err) {
    console.error("Failed loading directory:", err);
  }
}

function navigateFolder(url, e) {
  if (e) {
    if (e.ctrlKey || e.metaKey || e.shiftKey || e.button === 1) return;
    e.preventDefault();
  }
  loadDirectory(url, true);
}

function renderRowHtml(item, readOnly) {
  let iconSvg = '';
  if (item.isDir) {
    iconSvg = '<svg class="file-icon icon-folder" viewBox="0 0 24 24"><path d="M22 19a2 2 0 0 1-2 2H4a2 2 0 0 1-2-2V5a2 2 0 0 1 2-2h5l2 3h9a2 2 0 0 1 2 2z"/></svg>';
  } else if (item.iconType === "video") {
    iconSvg = '<svg class="file-icon icon-video" viewBox="0 0 24 24"><rect x="2" y="4" width="20" height="16" rx="2"/><path d="m10 9 5 3-5 3V9z"/></svg>';
  } else if (item.iconType === "audio") {
    iconSvg = '<svg class="file-icon icon-audio" viewBox="0 0 24 24"><path d="M9 18V5l12-2v13"/><circle cx="6" cy="18" r="3"/><circle cx="18" cy="16" r="3"/></svg>';
  } else if (item.iconType === "image") {
    iconSvg = '<svg class="file-icon icon-image" viewBox="0 0 24 24"><rect x="3" y="3" width="18" height="18" rx="2"/><circle cx="8.5" cy="8.5" r="1.5"/><path d="m21 15-5-5L5 21"/></svg>';
  } else if (item.iconType === "archive") {
    iconSvg = '<svg class="file-icon icon-archive" viewBox="0 0 24 24"><path d="M21 8V5a2 2 0 0 0-2-2H5a2 2 0 0 0-2 2v3m18 0v11a2 2 0 0 1-2 2H5a2 2 0 0 1-2-2V8m18 0H3m7 4h4"/></svg>';
  } else if (item.iconType === "code") {
    iconSvg = '<svg class="file-icon icon-code" viewBox="0 0 24 24"><polyline points="16 18 22 12 16 6"/><polyline points="8 6 2 12 8 18"/></svg>';
  } else {
    iconSvg = '<svg class="file-icon icon-document" viewBox="0 0 24 24"><path d="M14 2H6a2 2 0 0 0-2 2v16a2 2 0 0 0 2 2h12a2 2 0 0 0 2-2V8zM14 2v6h6"/></svg>';
  }

  let nameInner = '';
  if (item.isDir) {
    nameInner = iconSvg + '<a class="file-link file-link-dir" href="' + escapeHtml(item.url) + '" onclick="navigateFolder(this.getAttribute(\'href\'), event)">' + escapeHtml(item.name) + '</a>';
  } else if (item.iconType === "video" || item.iconType === "audio") {
    nameInner = iconSvg + '<a class="file-link" href="' + escapeHtml(item.url) + '" data-url="' + escapeHtml(item.url) + '" data-name="' + escapeHtml(item.name) + '" data-type="' + escapeHtml(item.iconType) + '" data-size="' + escapeHtml(item.sizeFormatted) + '" onclick="handleMediaClick(this, event)">' + escapeHtml(item.name) + '</a><span class="media-stream-badge">STREAM</span>';
  } else if (item.iconType === "image") {
    nameInner = iconSvg + '<a class="file-link" href="' + escapeHtml(item.url) + '" data-url="' + escapeHtml(item.url) + '" data-name="' + escapeHtml(item.name) + '" data-size="' + escapeHtml(item.sizeFormatted) + '" onclick="handleImageClick(this, event)">' + escapeHtml(item.name) + '</a>';
  } else {
    nameInner = iconSvg + '<a class="file-link" href="' + escapeHtml(item.url) + '">' + escapeHtml(item.name) + '</a>';
  }

  let actionsHtml = '<div style="display:inline-flex; gap: 4px; align-items: center; justify-content: flex-end;">';
  if (item.isMedia) {
    actionsHtml += '<button type="button" class="btn-icon-only btn-icon-play" title="Stream Media" data-url="' + escapeHtml(item.url) + '" data-name="' + escapeHtml(item.name) + '" data-type="' + escapeHtml(item.iconType) + '" data-size="' + escapeHtml(item.sizeFormatted) + '" onclick="handleMediaClick(this, event)">' +
      '<svg class="svg-icon" viewBox="0 0 24 24"><polygon points="5 3 19 12 5 21 5 3"/></svg>' +
    '</button>';
  }

  if (item.isDir) {
    actionsHtml += '<div class="folder-dropdown-wrap">' +
      '<button type="button" class="btn-icon-only" title="Download Folder Options" onclick="toggleRowFolderMenu(event, this)">' +
        '<svg class="svg-icon" viewBox="0 0 24 24"><circle cx="12" cy="12" r="1.5"/><circle cx="19" cy="12" r="1.5"/><circle cx="5" cy="12" r="1.5"/></svg>' +
      '</button>' +
      '<div class="folder-menu row-folder-menu" onclick="event.stopPropagation()">' +
        '<div class="folder-menu-header">' + escapeHtml(item.name) + '</div>' +
        '<div class="folder-menu-item" onclick="downloadFileWithProgress(\'' + escapeHtml(item.url) + '?action=zip\', \'' + escapeHtml(item.name) + '.zip\')">' +
          '<svg viewBox="0 0 24 24"><path d="M21 8V5a2 2 0 0 0-2-2H5a2 2 0 0 0-2 2v3m18 0v11a2 2 0 0 1-2 2H5a2 2 0 0 1-2-2V8m18 0H3m7 4h4"/></svg>' +
          'Download as ZIP' +
        '</div>' +
        '<div class="folder-menu-item" onclick="downloadFolderFilesOneByOne(\'' + escapeHtml(item.url) + '\')">' +
          '<svg viewBox="0 0 24 24"><path d="M21 15v4a2 2 0 0 1-2 2H5a2 2 0 0 1-2-2v-4M7 10l5 5 5-5M12 15V3"/></svg>' +
          'Download Files (One-by-One)' +
        '</div>' +
      '</div>' +
    '</div>';
  } else {
    actionsHtml += '<button type="button" class="btn-icon-only" title="Download file" onclick="downloadFileWithProgress(\'' + escapeHtml(item.url) + '?download=1\', \'' + escapeHtml(item.name) + '\')">' +
      '<svg class="svg-icon" viewBox="0 0 24 24"><path d="M21 15v4a2 2 0 0 1-2 2H5a2 2 0 0 1-2-2v-4M7 10l5 5 5-5M12 15V3"/></svg>' +
    '</button>';
  }

  if (!readOnly) {
    actionsHtml += '<button type="button" class="btn-icon-only btn-icon-danger" title="Delete" onclick="deleteItem(\'' + escapeHtml(item.name) + '\', event)">' +
      '<svg class="svg-icon" viewBox="0 0 24 24"><path d="M3 6h18M19 6v14a2 2 0 0 1-2 2H7a2 2 0 0 1-2-2V6m3 0V4a2 2 0 0 1 2-2h4a2 2 0 0 1 2 2v2M10 11v6M14 11v6"/></svg>' +
    '</button>';
  }
  actionsHtml += '</div>';

  return '<tr class="file-row" data-name="' + escapeHtml(item.name) + '" data-size="' + (item.sizeBytes || 0) + '" data-time="' + (item.modTimeUnix || 0) + '" data-isdir="' + (item.isDir ? '1' : '0') + '" data-type="' + escapeHtml(item.iconType || 'document') + '">' +
    '<td class="col-name"><div class="file-name-cell">' + nameInner + '</div></td>' +
    '<td class="col-size">' + escapeHtml(item.sizeFormatted) + '</td>' +
    '<td class="col-date">' + escapeHtml(item.modTime) + '</td>' +
    '<td class="col-actions">' + actionsHtml + '</td>' +
  '</tr>';
}

function submitMkdir(e) {
  if (e) e.preventDefault();
  const input = document.getElementById("mkdir-name");
  const dirname = input.value.trim();
  if (!dirname) return;
  const targetUrl = window.location.pathname + (window.location.pathname.includes("?") ? "&" : "?") + "action=mkdir";
  const formData = new FormData();
  formData.append("dirname", dirname);
  fetch(targetUrl, {
    method: "POST",
    headers: { "X-Requested-With": "XMLHttpRequest" },
    body: formData
  }).then(resp => {
    hideMkdirModal();
    if (resp.ok) {
      showToast("Folder created: " + dirname);
      loadDirectory(window.location.pathname, false);
    } else {
      resp.text().then(t => alert("Failed to create folder: " + t));
    }
  }).catch(err => alert("Error: " + err));
}

function deleteItem(targetName, e) {
  if (e) e.stopPropagation();
  if (!confirm("Are you sure you want to delete '" + targetName + "'?")) return;
  const targetUrl = window.location.pathname + (window.location.pathname.includes("?") ? "&" : "?") + "action=delete";
  const formData = new FormData();
  formData.append("target", targetName);
  fetch(targetUrl, {
    method: "POST",
    headers: { "X-Requested-With": "XMLHttpRequest" },
    body: formData
  }).then(resp => {
    if (resp.ok) {
      showToast("Deleted " + targetName);
      loadDirectory(window.location.pathname, false);
    } else {
      resp.text().then(t => alert("Delete failed: " + t));
    }
  }).catch(err => alert("Delete error: " + err));
}

// Helper: recursively resolve and create nested subdirectories in browser File System Access API
async function getSubdirectoryHandle(rootDirHandle, pathStr) {
  const segments = pathStr.split("/").map(s => s.trim()).filter(s => s.length > 0);
  let currentHandle = rootDirHandle;
  for (const seg of segments) {
    currentHandle = await currentHandle.getDirectoryHandle(seg, { create: true });
  }
  return currentHandle;
}

// Downloads all folder files one-by-one, preserving subfolder hierarchy
async function downloadFolderFilesOneByOne(folderUrl) {
  closeAllMenus();

  showToast("Fetching folder structure...");
  let files = [];
  try {
    const resp = await fetch(folderUrl + (folderUrl.includes("?") ? "&" : "?") + "action=folder_files");
    files = await resp.json();
  } catch (e) {
    alert("Failed to retrieve folder structure: " + e);
    return;
  }

  if (!Array.isArray(files) || files.length === 0) {
    alert("This folder is empty or contains no files to download.");
    return;
  }

  // Check for modern File System Access API (showDirectoryPicker supported in Chrome, Edge, Opera, Brave)
  if (window.showDirectoryPicker) {
    let destDirHandle = null;
    try {
      destDirHandle = await window.showDirectoryPicker({
        mode: "readwrite"
      });
    } catch (e) {
      if (e.name === "AbortError") {
        // User cancelled folder picker
        return;
      }
      console.warn("showDirectoryPicker failed, falling back to direct downloads:", e);
    }

    if (destDirHandle) {
      // Open sidebar if collapsed
      const sidebar = document.getElementById("transfer-sidebar");
      if (sidebar) sidebar.classList.remove("collapsed");

      showToast("Saving " + files.length + " files with folder structure preserved...");

      for (let i = 0; i < files.length; i++) {
        const f = files[i];
        const fileId = transferIdCounter++;
        const tItem = {
          id: fileId,
          name: f.path || f.name,
          type: "download",
          progress: 0,
          status: "running",
          metaText: "File " + (i + 1) + " of " + files.length + " (0%)",
          speed: ""
        };
        transfers.push(tItem);
        renderTransfers();

        try {
          // Parse relative path segments to create subfolder hierarchy
          const lastSlash = f.path.lastIndexOf("/");
          let targetDir = destDirHandle;
          let targetFilename = f.name;

          if (lastSlash !== -1) {
            const subDirRel = f.path.substring(0, lastSlash);
            targetDir = await getSubdirectoryHandle(destDirHandle, subDirRel);
            targetFilename = f.path.substring(lastSlash + 1);
          }

          // Stream file from server with chunk progress & speed calculation
          const fileResp = await fetch(f.url + "?download=1");
          if (!fileResp.ok) throw new Error("HTTP " + fileResp.status);

          const contentLength = parseInt(fileResp.headers.get("content-length") || "0", 10);
          const fileHandle = await targetDir.getFileHandle(targetFilename, { create: true });
          const writable = await fileHandle.createWritable();

          if (fileResp.body && fileResp.body.getReader) {
            const reader = fileResp.body.getReader();
            let receivedBytes = 0;
            let lastTime = Date.now();
            let lastBytes = 0;

            while (true) {
              const { done, value } = await reader.read();
              if (done) break;
              await writable.write(value);
              receivedBytes += value.length;

              const now = Date.now();
              const timeDiff = (now - lastTime) / 1000;
              if (timeDiff >= 0.35) {
                const bytesDiff = receivedBytes - lastBytes;
                const speedMB = (bytesDiff / (1024 * 1024)) / timeDiff;
                tItem.speed = speedMB > 0.05 ? speedMB.toFixed(2) + " MB/s" : (bytesDiff / 1024 / timeDiff).toFixed(0) + " KB/s";
                lastTime = now;
                lastBytes = receivedBytes;
              }

              if (contentLength > 0) {
                tItem.progress = Math.min(99, Math.round((receivedBytes / contentLength) * 100));
                tItem.metaText = "File " + (i + 1) + "/" + files.length + " (" + formatBytes(receivedBytes) + " / " + formatBytes(contentLength) + ")";
              } else {
                tItem.metaText = "File " + (i + 1) + "/" + files.length + " (" + formatBytes(receivedBytes) + ")";
              }
              renderTransfers();
            }
            await writable.close();
          } else {
            const blob = await fileResp.blob();
            await writable.write(blob);
            await writable.close();
          }

          tItem.progress = 100;
          tItem.status = "complete";
          tItem.metaText = "Saved (" + (i + 1) + "/" + files.length + ")";
          tItem.speed = "";
          saveTransfers();
          renderTransfers();
        } catch (err) {
          console.error("Failed downloading file " + f.path, err);
          tItem.status = "failed";
          tItem.metaText = "Error saving file";
          saveTransfers();
          renderTransfers();
        }
      }
      showToast("All " + files.length + " files saved with folder hierarchy!");
      return;
    }
  }

  // Fallback for browsers without showDirectoryPicker (Firefox / Safari / Mobile)
  const useZip = confirm(
    "Direct folder creation is not natively supported by your browser engine without WebKit directory permissions.\n\n" +
    "Tip: Downloading as ZIP retains 100% of the directory hierarchy ('A/A1', 'A/A2') automatically when extracted!\n\n" +
    "Click OK to download as ZIP (retains folder structure)\nClick Cancel to download individual files."
  );

  if (useZip) {
    window.location.href = folderUrl + (folderUrl.includes("?") ? "&" : "?") + "action=zip";
    trackDownload("Folder (ZIP)", folderUrl + "?action=zip");
    return;
  }

  showToast("Downloading " + files.length + " files one-by-one...");
  let delay = 0;
  files.forEach((f, idx) => {
    setTimeout(() => {
      const fileId = transferIdCounter++;
      const downloadName = f.path ? f.path.replace(/\//g, "_") : f.name;
      const tItem = {
        id: fileId,
        name: downloadName,
        type: "download",
        progress: 100,
        status: "complete",
        metaText: "File " + (idx + 1) + " of " + files.length,
        speed: ""
      };
      transfers.push(tItem);
      saveTransfers();
      renderTransfers();

      const a = document.createElement("a");
      a.href = f.url + "?download=1";
      a.download = downloadName;
      document.body.appendChild(a);
      a.click();
      document.body.removeChild(a);
    }, delay);
    delay += 400;
  });
}

function toggleCurrentFolderMenu(e) {
  if (e) e.stopPropagation();
  const menu = document.getElementById("current-folder-menu");
  const wasOpen = menu && menu.classList.contains("show");
  closeAllMenus();
  if (menu && !wasOpen) {
    menu.classList.add("show");
    const rect = menu.getBoundingClientRect();
    if (rect.bottom > window.innerHeight - 15) {
      menu.style.top = "auto";
      menu.style.bottom = "calc(100% + 4px)";
    } else {
      menu.style.top = "calc(100% + 4px)";
      menu.style.bottom = "auto";
    }
  }
}

function toggleRowFolderMenu(e, btn) {
  if (e) e.stopPropagation();
  const menu = btn.nextElementSibling;
  const wasOpen = menu && menu.classList.contains("show");
  closeAllMenus();
  if (menu && !wasOpen) {
    menu.classList.add("show");
    const rect = menu.getBoundingClientRect();
    if (rect.bottom > window.innerHeight - 15) {
      menu.style.top = "auto";
      menu.style.bottom = "calc(100% + 4px)";
    } else {
      menu.style.top = "calc(100% + 4px)";
      menu.style.bottom = "auto";
    }
  }
}

function closeAllMenus() {
  document.querySelectorAll(".folder-menu").forEach(m => m.classList.remove("show"));
  const subMenu = document.getElementById("subtitle-menu");
  if (subMenu) subMenu.classList.remove("show");
}

document.addEventListener("click", () => {
  closeAllMenus();
});

async function uploadFiles(fileList) {
  if (!fileList || fileList.length === 0) return;

  const files = Array.from(fileList);
  showProgressModal(files.length);

  const sidebar = document.getElementById("transfer-sidebar");
  const resizer = document.getElementById("transfer-resizer");
  if (sidebar) sidebar.classList.remove("collapsed");
  if (resizer) resizer.classList.remove("hidden");

  const baseDir = window.location.pathname;
  const totalBatchBytes = files.reduce((acc, f) => acc + f.size, 0);
  let completedBatchBytes = 0;

  for (let i = 0; i < files.length; i++) {
    const file = files[i];
    const relPath = file.webkitRelativePath || file.name;
    const transferId = transferIdCounter++;
    const tItem = {
      id: transferId,
      name: relPath,
      type: "upload",
      progress: 0,
      status: "running",
      metaText: "Checking resume state...",
      speed: "",
      timestamp: Date.now()
    };
    const ulState = {
      id: transferId,
      file: file,
      baseDir: baseDir,
      relPath: relPath,
      offset: 0,
      total: file.size,
      xhr: null,
      paused: false,
      cancelled: false
    };
    activeUploads.set(transferId, ulState);
    transfers.push(tItem);
    saveTransfers();
    renderTransfers();

    await runChunkedUploadLoop(tItem, ulState, (loadedInFile) => {
      const overall = totalBatchBytes > 0
        ? Math.min(99, Math.round(((completedBatchBytes + loadedInFile) / totalBatchBytes) * 100))
        : 100;
      updateProgress(overall, "Uploading (" + (i + 1) + "/" + files.length + "): " + relPath + " (" + overall + "%)");
    });
    completedBatchBytes += file.size;
  }

  const anyFailedOrPaused = transfers.some(t => t.type === "upload" && (t.status === "paused" || t.status === "interrupted" || t.status === "failed"));
  if (!anyFailedOrPaused) {
    updateProgress(100, "Upload complete!");
    setTimeout(hideProgressModal, 450);
  } else {
    hideProgressModal();
  }
  loadDirectory(window.location.pathname, false);
}

async function queryUploadOffset(baseDir, relPath) {
  try {
    const url = baseDir + (baseDir.includes("?") ? "&" : "?") + "action=upload_status&path=" + encodeURIComponent(relPath);
    const resp = await fetch(url);
    if (resp.ok) {
      const data = await resp.json();
      if (data && data.exists && typeof data.offset === "number") {
        return data.offset;
      }
    }
  } catch (_) {}
  return 0;
}

async function resumeChunkedUpload(tItem, ulState) {
  ulState.paused = false;
  tItem.status = "running";
  tItem.metaText = "Syncing offset...";
  renderTransfers();
  await runChunkedUploadLoop(tItem, ulState, null);
  if (tItem.status === "complete") {
    loadDirectory(window.location.pathname, false);
  }
}

async function runChunkedUploadLoop(tItem, ulState, batchProgressCb) {
  // Check if a partial upload (.goshare.part) already exists on server so interrupted uploads auto-resume!
  const serverOffset = await queryUploadOffset(ulState.baseDir, ulState.relPath);
  if (serverOffset > 0 && serverOffset <= ulState.total) {
    ulState.offset = serverOffset;
    if (serverOffset > 0) {
      showToast("Resuming " + ulState.relPath + " from " + formatBytes(serverOffset));
    }
  } else {
    ulState.offset = 0;
  }

  let lastTime = Date.now();
  let lastBytes = ulState.offset;

  let finalized = false;
  while (!finalized && (ulState.offset <= ulState.total)) {
    if (ulState.paused || ulState.cancelled) return;

    const nextEnd = ulState.total === 0 ? 0 : Math.min(ulState.total, ulState.offset + UPLOAD_CHUNK_SIZE);
    const slice = ulState.total === 0 ? new Blob([]) : ulState.file.slice(ulState.offset, nextEnd);
    const isFinal = nextEnd >= ulState.total;

    try {
      const res = await sendUploadChunk(ulState, slice, ulState.offset, ulState.total, isFinal, (chunkLoaded) => {
        const totalLoaded = ulState.offset + chunkLoaded;
        const now = Date.now();
        const timeDiff = (now - lastTime) / 1000;
        if (timeDiff >= 0.35) {
          const bytesDiff = totalLoaded - lastBytes;
          const speedMB = (bytesDiff / (1024 * 1024)) / timeDiff;
          tItem.speed = speedMB > 0.05 ? speedMB.toFixed(2) + " MB/s" : (bytesDiff > 0 ? Math.round(bytesDiff / 1024 / timeDiff) + " KB/s" : "");
          lastTime = now;
          lastBytes = totalLoaded;
        }
        const pct = ulState.total > 0 ? Math.min(99, Math.round((totalLoaded / ulState.total) * 100)) : 100;
        tItem.progress = pct;
        tItem.metaText = formatBytes(totalLoaded) + " / " + formatBytes(ulState.total);
        if (batchProgressCb) batchProgressCb(totalLoaded);
        renderTransfers();
      });

      ulState.offset = typeof res.offset === "number" ? res.offset : nextEnd;
      if (res.completed || ulState.total === 0) {
        finalized = true;
        tItem.progress = 100;
        tItem.status = "complete";
        tItem.metaText = "Uploaded (" + formatBytes(ulState.total) + ")";
        tItem.speed = "";
        activeUploads.delete(ulState.id);
        saveTransfers();
        renderTransfers();
        return;
      }
    } catch (err) {
      if (ulState.cancelled) return;
      if (ulState.paused || (err && err.aborted)) {
        tItem.status = "paused";
        tItem.speed = "";
        tItem.metaText = "Paused at " + formatBytes(ulState.offset) + " / " + formatBytes(ulState.total);
        saveTransfers();
        renderTransfers();
        return;
      }
      if (err && typeof err.currentOffset === "number") {
        ulState.offset = err.currentOffset;
        continue;
      }
      tItem.status = "interrupted";
      tItem.speed = "";
      tItem.metaText = "Interrupted at " + formatBytes(ulState.offset) + " / " + formatBytes(ulState.total);
      saveTransfers();
      renderTransfers();
      return;
    }
  }
}

function sendUploadChunk(ulState, blobSlice, offset, total, isFinal, onProgress) {
  return new Promise((resolve, reject) => {
    const sep = ulState.baseDir.includes("?") ? "&" : "?";
    const url = ulState.baseDir + sep +
      "action=upload_chunk" +
      "&path=" + encodeURIComponent(ulState.relPath) +
      "&offset=" + offset +
      "&total=" + total +
      (isFinal ? "&final=1" : "");

    const xhr = new XMLHttpRequest();
    ulState.xhr = xhr;
    xhr.open("POST", url, true);
    xhr.setRequestHeader("Content-Type", "application/octet-stream");
    xhr.setRequestHeader("X-Requested-With", "XMLHttpRequest");

    xhr.upload.onprogress = function(e) {
      if (e.lengthComputable && onProgress) {
        onProgress(e.loaded);
      }
    };

    xhr.onabort = function() {
      ulState.xhr = null;
      reject({ aborted: true });
    };

    xhr.onerror = function() {
      ulState.xhr = null;
      reject(new Error("Network error"));
    };

    xhr.onload = function() {
      ulState.xhr = null;
      if (xhr.status >= 200 && xhr.status < 300) {
        try {
          resolve(JSON.parse(xhr.responseText));
        } catch (_) {
          resolve({ completed: isFinal, offset: offset + blobSlice.size });
        }
      } else if (xhr.status === 409) {
        try {
          const d = JSON.parse(xhr.responseText);
          reject({ currentOffset: d.currentOffset });
        } catch (_) {
          reject(new Error("Offset conflict"));
        }
      } else {
        let msg = "HTTP " + xhr.status;
        try {
          const d = JSON.parse(xhr.responseText);
          if (d && d.message) msg = d.message;
        } catch (_) {}
        reject(new Error(msg));
      }
    };

    xhr.send(blobSlice);
  });
}

function handleFileInputChange(input) {
  if (!input.files || input.files.length === 0) return;
  uploadFiles(input.files);
  input.value = "";
}

function handleFolderInputChange(input) {
  if (!input.files || input.files.length === 0) return;
  uploadFiles(input.files);
  input.value = "";
}

const overlay = document.getElementById("dropzone-overlay");
if (overlay) {
  let dragCounter = 0;
  window.addEventListener("dragenter", (e) => {
    e.preventDefault();
    dragCounter++;
    overlay.classList.add("active");
  });
  window.addEventListener("dragleave", (e) => {
    e.preventDefault();
    dragCounter--;
    if (dragCounter <= 0) {
      dragCounter = 0;
      overlay.classList.remove("active");
    }
  });
  window.addEventListener("dragover", (e) => {
    e.preventDefault();
  });
  window.addEventListener("drop", (e) => {
    e.preventDefault();
    dragCounter = 0;
    overlay.classList.remove("active");
    if (e.dataTransfer && e.dataTransfer.files && e.dataTransfer.files.length > 0) {
      uploadFiles(e.dataTransfer.files);
    }
  });
}

/* Media Player Controller */
const video = document.getElementById("webui-video");
const audioDeck = document.getElementById("webui-audio-deck");
const audioEq = document.getElementById("audio-eq");
const mediaModal = document.getElementById("media-modal");
const mediaTitle = document.getElementById("media-title");
const mediaSize = document.getElementById("media-size");
const mediaTypeBadge = document.getElementById("media-type-badge");
const mediaDownloadLink = document.getElementById("media-download-link");
const mediaExtLink = document.getElementById("media-ext-link");
const timeCurrent = document.getElementById("time-current");
const timeDuration = document.getElementById("time-duration");
const scrubberProgress = document.getElementById("scrubber-progress");
const scrubberBuffer = document.getElementById("scrubber-buffer");
const scrubberThumb = document.getElementById("scrubber-thumb");
const scrubberTooltip = document.getElementById("scrubber-tooltip");
const iconPlay = document.getElementById("icon-play");
const iconPause = document.getElementById("icon-pause");
const iconVolHigh = document.getElementById("icon-vol-high");
const iconVolMute = document.getElementById("icon-vol-mute");
const volSlider = document.getElementById("vol-slider");
const speedLabel = document.getElementById("speed-label");
const btnPip = document.getElementById("btn-pip");
const btnFullscreen = document.getElementById("btn-fullscreen");
const bufferingOverlay = document.getElementById("media-buffering");

const speeds = [0.5, 1.0, 1.25, 1.5, 2.0];
let currentSpeedIdx = 1;
let isMediaOpen = false;
let currentMediaType = "video";
let currentMediaUrl = "";
let subtitleEntries = [];
let activeSubtitleTrack = null;
const managedTextTracks = new WeakSet();
const hookCueTracks = new WeakSet();
let uploadedSubBlobUrls = [];
let pendingSeekTime = 0;
let pendingSubIndex = -1;
let subPreviewTimer = null;
let isPiPActive = false;
const SUB_STYLE_KEY = "goshare_sub_style_v1";
const DEFAULT_SUB_STYLE = { fontSize: 22, bottomPct: 8, color: "#ffffff", bg: "pill", font: "sans" };
let subStyle = { ...DEFAULT_SUB_STYLE };
try {
  const savedSubStyle = localStorage.getItem(SUB_STYLE_KEY);
  if (savedSubStyle) {
    subStyle = { ...DEFAULT_SUB_STYLE, ...JSON.parse(savedSubStyle) };
  }
} catch (_) {}
let isPseudoFullscreen = false;
let fullscreenIdleTimer = null;
let isScrubbing = false;
let scrubTargetPct = 0;

function isMediaFullscreen() {
  return !!(document.fullscreenElement || document.webkitFullscreenElement || document.mozFullScreenElement || isPseudoFullscreen);
}

function resetFullscreenIdle() {
  const box = document.querySelector(".media-player-box");
  if (!box) return;
  box.classList.remove("fullscreen-idle");
  if (fullscreenIdleTimer) clearTimeout(fullscreenIdleTimer);
  const menu = document.getElementById("subtitle-menu");
  const menuOpen = menu && menu.classList.contains("show");
  if (isMediaFullscreen() && !video.paused && !menuOpen) {
    fullscreenIdleTimer = setTimeout(() => {
      box.classList.add("fullscreen-idle");
    }, 2500);
  }
}

document.addEventListener("mousemove", resetFullscreenIdle);
document.addEventListener("mousedown", resetFullscreenIdle);
document.addEventListener("touchstart", resetFullscreenIdle);
document.addEventListener("touchmove", resetFullscreenIdle);

function copyStreamUrl(e) {
  if (e) e.stopPropagation();
  const fullUrl = location.origin + currentMediaUrl;
  if (navigator.clipboard && navigator.clipboard.writeText) {
    navigator.clipboard.writeText(fullUrl).then(() => {
      showToast("Stream URL copied! Open VLC/Kodi -> Network Stream");
    }).catch(() => {
      prompt("Copy Stream URL for VLC / Kodi:", fullUrl);
    });
  } else {
    prompt("Copy Stream URL for VLC / Kodi:", fullUrl);
  }
}

function showToast(msg) {
  const toast = document.getElementById("stream-toast");
  if (!toast) return;
  toast.innerText = msg;
  toast.classList.add("show");
  setTimeout(() => { toast.classList.remove("show"); }, 3200);
}

function toggleSubtitleMenu(e) {
  if (e) e.stopPropagation();
  const menu = document.getElementById("subtitle-menu");
  if (menu) menu.classList.toggle("show");
}

document.addEventListener("click", () => {
  const menu = document.getElementById("subtitle-menu");
  if (menu) menu.classList.remove("show");
});

function clearUploadedSubBlobs() {
  uploadedSubBlobUrls.forEach(u => {
    try { URL.revokeObjectURL(u); } catch (_) {}
  });
  uploadedSubBlobUrls = [];
}

function syncSubtitleStyleControls() {
  const posSlider = document.getElementById("sub-pos-slider");
  const posVal = document.getElementById("sub-pos-val");
  const sizeSlider = document.getElementById("sub-size-slider");
  const sizeVal = document.getElementById("sub-size-val");
  if (posSlider) posSlider.value = subStyle.bottomPct;
  if (posVal) posVal.innerText = subStyle.bottomPct + "%";
  if (sizeSlider) sizeSlider.value = subStyle.fontSize;
  if (sizeVal) sizeVal.innerText = subStyle.fontSize + "px";

  document.querySelectorAll("#sub-color-group .sub-color-dot").forEach(btn => {
    btn.classList.toggle("active", btn.getAttribute("data-sub-color") === subStyle.color);
  });
  document.querySelectorAll("#sub-bg-group .sub-opt-btn").forEach(btn => {
    btn.classList.toggle("active", btn.getAttribute("data-sub-bg") === subStyle.bg);
  });
  document.querySelectorAll("#sub-font-group .sub-opt-btn").forEach(btn => {
    btn.classList.toggle("active", btn.getAttribute("data-sub-font") === subStyle.font);
  });
}

function applyStyleToCueElem(el) {
  const fsBoost = isMediaFullscreen() ? 1.15 : 1.0;
  el.style.fontSize = Math.round(subStyle.fontSize * fsBoost) + "px";
  el.style.color = subStyle.color || "#ffffff";
  el.style.fontFamily = subStyle.font === "mono"
    ? 'ui-monospace, SFMono-Regular, "SF Mono", Menlo, Consolas, monospace'
    : '-apple-system, BlinkMacSystemFont, "Segoe UI", Roboto, sans-serif';

  if (subStyle.bg === "solid") {
    el.style.backgroundColor = "rgba(0, 0, 0, 0.94)";
    el.style.textShadow = "none";
  } else if (subStyle.bg === "none") {
    el.style.backgroundColor = "transparent";
    el.style.textShadow = "0 2px 4px rgba(0, 0, 0, 0.98), 0 0 3px #000, -1px -1px 0 #000, 1px -1px 0 #000, -1px 1px 0 #000, 1px 1px 0 #000";
  } else {
    el.style.backgroundColor = "rgba(13, 17, 23, 0.78)";
    el.style.textShadow = "0 1px 3px rgba(0, 0, 0, 0.9)";
  }
}

function updateSubtitleStyle(partial, showPreview) {
  subStyle = { ...subStyle, ...partial };
  try {
    localStorage.setItem(SUB_STYLE_KEY, JSON.stringify(subStyle));
  } catch (_) {}
  syncSubtitleStyleControls();
  renderActiveSubtitles(showPreview && (!activeSubtitleTrack || !activeSubtitleTrack.activeCues || activeSubtitleTrack.activeCues.length === 0));
}

function resetSubtitleStyle(e) {
  if (e) e.stopPropagation();
  subStyle = { ...DEFAULT_SUB_STYLE };
  try {
    localStorage.removeItem(SUB_STYLE_KEY);
  } catch (_) {}
  syncSubtitleStyleControls();
  renderActiveSubtitles(true);
}

function bindTrackCueListener(tr) {
  if (!tr || hookCueTracks.has(tr)) return;
  hookCueTracks.add(tr);
  tr.addEventListener("cuechange", () => {
    if (tr === activeSubtitleTrack) {
      renderActiveSubtitles(false);
    }
  });
}

function renderActiveSubtitles(showSamplePreview) {
  const overlay = document.getElementById("subtitle-overlay");
  if (!overlay) return;
  overlay.innerHTML = "";

  if (showSamplePreview) {
    if (subPreviewTimer) clearTimeout(subPreviewTimer);
    subPreviewTimer = setTimeout(() => {
      subPreviewTimer = null;
      renderActiveSubtitles(false);
    }, 2200);
  }

  const cues = (activeSubtitleTrack && activeSubtitleTrack.activeCues)
    ? Array.from(activeSubtitleTrack.activeCues)
    : [];

  if (cues.length === 0) {
    if (showSamplePreview) {
      const bottomLayer = document.createElement("div");
      bottomLayer.className = "subtitle-layer subtitle-layer-bottom";
      bottomLayer.style.bottom = subStyle.bottomPct + "%";
      const pill = document.createElement("div");
      pill.className = "subtitle-cue-line";
      pill.innerText = "Sample Subtitle — Position & Style Preview";
      applyStyleToCueElem(pill);
      bottomLayer.appendChild(pill);
      overlay.appendChild(bottomLayer);
    }
    return;
  }

  if (subPreviewTimer) {
    clearTimeout(subPreviewTimer);
    subPreviewTimer = null;
  }

  const topCues = [];
  const midCues = [];
  const botCues = [];
  const absCues = [];

  cues.forEach(cue => {
    const line = cue.line;
    const pos = cue.position;
    const hasNumericLine = typeof line === "number" && !isNaN(line);
    const hasNumericPos = typeof pos === "number" && !isNaN(pos);

    if (!cue.snapToLines && hasNumericLine && hasNumericPos && Math.round(pos) !== 50) {
      absCues.push(cue);
    } else if (hasNumericLine && ((!cue.snapToLines && line <= 30) || (cue.snapToLines && line >= 0 && line <= 3))) {
      topCues.push(cue);
    } else if (hasNumericLine && !cue.snapToLines && line > 30 && line < 70) {
      midCues.push(cue);
    } else {
      botCues.push(cue);
    }
  });

  const makeCueNode = (cue) => {
    const lineDiv = document.createElement("div");
    lineDiv.className = "subtitle-cue-line";
    if (cue.align === "left" || cue.align === "start") {
      lineDiv.style.textAlign = "left";
      lineDiv.style.alignSelf = "flex-start";
    } else if (cue.align === "right" || cue.align === "end") {
      lineDiv.style.textAlign = "right";
      lineDiv.style.alignSelf = "flex-end";
    }
    if (typeof cue.getCueAsHTML === "function") {
      lineDiv.appendChild(cue.getCueAsHTML());
    } else {
      lineDiv.innerText = cue.text || "";
    }
    applyStyleToCueElem(lineDiv);
    return lineDiv;
  };

  if (topCues.length > 0) {
    const topLayer = document.createElement("div");
    topLayer.className = "subtitle-layer subtitle-layer-top";
    topCues.forEach(c => topLayer.appendChild(makeCueNode(c)));
    overlay.appendChild(topLayer);
  }
  if (midCues.length > 0) {
    const midLayer = document.createElement("div");
    midLayer.className = "subtitle-layer subtitle-layer-mid";
    midCues.forEach(c => midLayer.appendChild(makeCueNode(c)));
    overlay.appendChild(midLayer);
  }
  if (botCues.length > 0) {
    const botLayer = document.createElement("div");
    botLayer.className = "subtitle-layer subtitle-layer-bottom";
    botLayer.style.bottom = subStyle.bottomPct + "%";
    botCues.forEach(c => botLayer.appendChild(makeCueNode(c)));
    overlay.appendChild(botLayer);
  }
  absCues.forEach(cue => {
    const node = makeCueNode(cue);
    node.classList.add("subtitle-cue-pos");
    node.style.left = cue.position + "%";
    node.style.top = cue.line + "%";
    overlay.appendChild(node);
  });
}

syncSubtitleStyleControls();

function renderSubtitleMenu() {
  const trackList = document.getElementById("subtitle-track-list");
  if (!trackList) return;
  trackList.innerHTML = "";

  const offItem = document.createElement("div");
  offItem.className = "subtitle-item" + (activeSubtitleTrack === null ? " active" : "");
  offItem.innerText = "Off";
  offItem.onclick = (e) => {
    e.stopPropagation();
    selectSubtitleTrackObj(null);
  };
  trackList.appendChild(offItem);

  subtitleEntries.forEach(entry => {
    const item = document.createElement("div");
    item.className = "subtitle-item" + (activeSubtitleTrack === entry.track ? " active" : "");
    item.innerText = entry.label;
    item.title = entry.label;
    item.onclick = (e) => {
      e.stopPropagation();
      selectSubtitleTrackObj(entry.track);
    };
    trackList.appendChild(item);
  });
}

function syncNativeTextTracks() {
  if (!video || !video.textTracks) return;
  let changed = false;
  let nativeIdx = 1;
  for (let i = 0; i < video.textTracks.length; i++) {
    const tr = video.textTracks[i];
    bindTrackCueListener(tr);
    if (managedTextTracks.has(tr)) continue;
    if (tr.kind !== "subtitles" && tr.kind !== "captions") continue;
    if (subtitleEntries.some(e => e.track === tr)) {
      nativeIdx++;
      continue;
    }
    const rawLabel = (tr.label || "").trim();
    const rawLang = (tr.language || "").trim();
    let label = rawLabel || (rawLang ? rawLang.toUpperCase() : ("Built-in Track " + nativeIdx));
    if (!label.includes("[")) {
      label += " [Built-in]";
    }
    tr.mode = (activeSubtitleTrack === tr) ? (isPiPActive ? "showing" : "hidden") : "disabled";
    subtitleEntries.push({ label: label, track: tr, isManaged: false });
    nativeIdx++;
    changed = true;
  }
  if (changed) {
    renderSubtitleMenu();
  }
}

if (video && video.textTracks && video.textTracks.addEventListener) {
  video.textTracks.addEventListener("addtrack", () => {
    syncNativeTextTracks();
  });
}

function selectSubtitleTrackObj(targetTrack) {
  activeSubtitleTrack = targetTrack || null;
  if (video && video.textTracks) {
    for (let i = 0; i < video.textTracks.length; i++) {
      const tr = video.textTracks[i];
      bindTrackCueListener(tr);
      tr.mode = (activeSubtitleTrack && tr === activeSubtitleTrack)
        ? (isPiPActive ? "showing" : "hidden")
        : "disabled";
    }
  }
  renderSubtitleMenu();
  renderActiveSubtitles(false);
  const menu = document.getElementById("subtitle-menu");
  if (menu) menu.classList.remove("show");
  resetFullscreenIdle();
}

function loadSubtitles(videoUrl) {
  subtitleEntries = [];
  activeSubtitleTrack = null;
  clearUploadedSubBlobs();
  renderSubtitleMenu();
  renderActiveSubtitles(false);

  while (video.firstChild) {
    if (video.firstChild.tagName === "TRACK") {
      video.removeChild(video.firstChild);
    } else {
      break;
    }
  }

  const expectedUrl = videoUrl;
  const subQueryUrl = videoUrl + (videoUrl.includes("?") ? "&" : "?") + "action=subtitles";
  fetch(subQueryUrl)
    .then(r => r.json())
    .then(tracks => {
      if (!isMediaOpen || currentMediaUrl !== expectedUrl) return;
      if (!Array.isArray(tracks) || tracks.length === 0) {
        syncNativeTextTracks();
        return;
      }
      tracks.forEach(t => {
        const label = t.label || t.title || "Subtitle";
        const trackElem = document.createElement("track");
        trackElem.kind = "subtitles";
        trackElem.label = label;
        trackElem.srclang = t.lang || "en";
        trackElem.src = t.url;
        if (trackElem.track) {
          trackElem.track.mode = "disabled";
          managedTextTracks.add(trackElem.track);
          bindTrackCueListener(trackElem.track);
          subtitleEntries.push({ label: label, track: trackElem.track, isManaged: true });
        }
        video.appendChild(trackElem);
      });
      syncNativeTextTracks();
      if (pendingSubIndex >= 0 && pendingSubIndex < subtitleEntries.length) {
        selectSubtitleTrackObj(subtitleEntries[pendingSubIndex].track);
        pendingSubIndex = -1;
      } else if (subtitleEntries.length > 0 && activeSubtitleTrack === null) {
        selectSubtitleTrackObj(subtitleEntries[0].track);
      } else {
        renderSubtitleMenu();
      }
    })
    .catch(() => {
      syncNativeTextTracks();
    });
}

function convertLocalTextToVtt(text, fileName) {
  const lower = (fileName || "").toLowerCase();
  text = text.replace(/\r\n/g, "\n");
  if (lower.endsWith(".vtt")) return text;

  if (lower.endsWith(".ass") || lower.endsWith(".ssa")) {
    const lines = text.split("\n");
    let out = "WEBVTT - Local ASS Subtitle\n\n";
    for (const rawLine of lines) {
      const line = rawLine.trim();
      if (!line.startsWith("Dialogue:")) continue;
      const rest = line.slice("Dialogue:".length).trim();
      const parts = rest.split(",");
      if (parts.length < 10) continue;
      const start = parts[1].trim();
      const end = parts[2].trim();
      const body = parts.slice(9).join(",").trim();
      const normTs = (t) => {
        const m = t.match(/(\d+):(\d{2}):(\d{2})\.(\d{1,3})/);
        if (!m) return null;
        const hh = m[1].padStart(2, "0");
        const ms = m[4].padEnd(3, "0").slice(0, 3);
        return hh + ":" + m[2] + ":" + m[3] + "." + ms;
      };
      const sTs = normTs(start);
      const eTs = normTs(end);
      if (!sTs || !eTs) continue;
      let cueSetting = "";
      if (/\\an[789]/.test(body)) cueSetting = " line:8%";
      else if (/\\an[456]/.test(body)) cueSetting = " line:50%";
      const cleaned = body
        .replace(/\\N|\\n/g, "\n")
        .replace(/\\h/g, " ")
        .replace(/\{[^}]*\}/g, "")
        .trim();
      if (cleaned) {
        out += sTs + " --> " + eTs + cueSetting + "\n" + cleaned + "\n\n";
      }
    }
    return out;
  }

  // SRT with {\anX} support -> WebVTT cue settings
  const blocks = text.trim().split(/\n\s*\n/);
  let out = "WEBVTT - Local SRT Subtitle\n\n";
  for (const blk of blocks) {
    const ls = blk.split("\n").map(s => s.trimEnd());
    const timeIdx = ls.findIndex(l => /\d{2}:\d{2}:\d{2}[,\.]\d{3}\s*-->/.test(l));
    if (timeIdx === -1) continue;
    const timeLine = ls[timeIdx].replace(/(\d{2}:\d{2}:\d{2}),(\d{3})/g, "$1.$2");
    const rawText = ls.slice(timeIdx + 1).join("\n");
    let cueSetting = "";
    if (/\{\s*\\an[789][^}]*\}/.test(rawText)) cueSetting = " line:8%";
    else if (/\{\s*\\an[456][^}]*\}/.test(rawText)) cueSetting = " line:50%";
    if (/\{\s*\\an[147][^}]*\}/.test(rawText)) cueSetting += " align:left";
    else if (/\{\s*\\an[369][^}]*\}/.test(rawText)) cueSetting += " align:right";
    const cleaned = rawText.replace(/\{\s*\\[^}]*\}/g, "").trim();
    if (cleaned) {
      out += timeLine + cueSetting + "\n" + cleaned + "\n\n";
    }
  }
  return out;
}

function handleLocalSubtitleUpload(input) {
  if (!input.files || input.files.length === 0) return;
  const file = input.files[0];
  const reader = new FileReader();
  reader.onload = function(e) {
    const vttText = convertLocalTextToVtt(e.target.result, file.name);
    const blob = new Blob([vttText], { type: "text/vtt" });
    const blobUrl = URL.createObjectURL(blob);
    uploadedSubBlobUrls.push(blobUrl);

    const label = "Local: " + file.name;
    const trackElem = document.createElement("track");
    trackElem.kind = "subtitles";
    trackElem.label = label;
    trackElem.srclang = "en";
    trackElem.src = blobUrl;
    if (trackElem.track) {
      managedTextTracks.add(trackElem.track);
      bindTrackCueListener(trackElem.track);
      subtitleEntries.push({ label: label, track: trackElem.track, isManaged: true });
    }
    video.appendChild(trackElem);
    if (trackElem.track) {
      selectSubtitleTrackObj(trackElem.track);
    }
  };
  reader.readAsText(file);
  input.value = "";
}

function handleOpenNewTab(elem) {
  if (!currentMediaUrl) return;
  const pos = Math.floor(video.currentTime || 0);
  const subIdx = activeSubtitleTrack
    ? subtitleEntries.findIndex(e => e.track === activeSubtitleTrack)
    : -1;
  let target = currentMediaUrl + "?action=play";
  if (pos > 0) target += "&t=" + pos;
  if (subIdx >= 0) target += "&sub=" + subIdx;
  elem.href = target;
  video.pause();
  setTimeout(() => {
    closeMediaPlayer();
  }, 60);
}

function handleMediaClick(elem, event) {
  if (event) event.preventDefault();
  const url = elem.getAttribute("data-url");
  const name = elem.getAttribute("data-name");
  const type = elem.getAttribute("data-type");
  const size = elem.getAttribute("data-size");
  openMediaPlayer(url, name, type, size, 0, -1);
}

function openMediaPlayer(url, name, type, size, startTimeSec, preferredSubIdx) {
  currentMediaType = type || "video";
  currentMediaUrl = url;
  isMediaOpen = true;
  pendingSeekTime = (startTimeSec && startTimeSec > 0) ? startTimeSec : 0;
  pendingSubIndex = (typeof preferredSubIdx === "number" && preferredSubIdx >= 0) ? preferredSubIdx : -1;

  mediaTitle.innerText = name;
  mediaTitle.title = name;
  mediaSize.innerText = size || "";
  mediaDownloadLink.onclick = function(e) {
    e.preventDefault();
    downloadFileWithProgress(url + "?download=1", name);
  };
  if (mediaExtLink) {
    mediaExtLink.href = url + "?action=play";
  }

  const subContainer = document.getElementById("subtitle-container");
  if (currentMediaType === "audio") {
    mediaTypeBadge.innerText = "AUDIO";
    mediaTypeBadge.classList.add("media-badge-audio");
    video.style.display = "none";
    audioDeck.classList.add("active");
    document.getElementById("audio-deck-title").innerText = name;
    btnPip.style.display = "none";
    btnFullscreen.style.display = "none";
    if (subContainer) subContainer.style.display = "none";
  } else {
    mediaTypeBadge.innerText = "VIDEO";
    mediaTypeBadge.classList.remove("media-badge-audio");
    video.style.display = "block";
    audioDeck.classList.remove("active");
    btnPip.style.display = "inline-flex";
    btnFullscreen.style.display = "inline-flex";
    if (subContainer) subContainer.style.display = "inline-flex";
    loadSubtitles(url);
  }

  video.src = url;
  video.playbackRate = speeds[currentSpeedIdx];
  video.currentTime = pendingSeekTime;
  scrubberProgress.style.width = "0%";
  scrubberBuffer.style.width = "0%";
  scrubberThumb.style.left = "0%";
  timeCurrent.innerText = pendingSeekTime > 0 ? formatTime(pendingSeekTime) : "00:00";
  timeDuration.innerText = "00:00";

  mediaModal.classList.add("show");
  video.play().catch(() => {});
}

function closeMediaPlayer() {
  if (!isMediaOpen) return;
  if (mediaModal && mediaModal.getAttribute("data-standalone") === "1") {
    const backUrl = mediaModal.getAttribute("data-back-url") || "/";
    window.location.href = backUrl;
    return;
  }
  isMediaOpen = false;
  isPseudoFullscreen = false;
  pendingSeekTime = 0;
  pendingSubIndex = -1;
  if (document.fullscreenElement) {
    if (document.exitFullscreen) document.exitFullscreen().catch(() => {});
  } else if (document.webkitFullscreenElement && document.webkitExitFullscreen) {
    document.webkitExitFullscreen();
  } else if (document.mozFullScreenElement && document.mozCancelFullScreen) {
    document.mozCancelFullScreen();
  }
  video.pause();
  video.removeAttribute("src");
  while (video.firstChild) {
    video.removeChild(video.firstChild);
  }
  subtitleEntries = [];
  activeSubtitleTrack = null;
  clearUploadedSubBlobs();
  renderActiveSubtitles(false);
  video.load();
  mediaModal.classList.remove("show");
  audioEq.classList.remove("playing");
  const box = document.querySelector(".media-player-box");
  if (box) {
    box.classList.remove("fullscreen-idle");
    box.classList.remove("is-fullscreen");
  }
  const fsEnter = document.getElementById("icon-fs-enter");
  const fsExit = document.getElementById("icon-fs-exit");
  if (fsEnter) fsEnter.style.display = "inline";
  if (fsExit) fsExit.style.display = "none";
  const subMenu = document.getElementById("subtitle-menu");
  if (subMenu) subMenu.classList.remove("show");
}

function handleMediaBackdropClick(event) {
  if (mediaModal && mediaModal.getAttribute("data-standalone") === "1") return;
  if (event.target === mediaModal) {
    closeMediaPlayer();
  }
}

function formatTime(seconds) {
  if (isNaN(seconds) || seconds < 0) return "00:00";
  const h = Math.floor(seconds / 3600);
  const m = Math.floor((seconds % 3600) / 60);
  const s = Math.floor(seconds % 60);
  const mStr = (m < 10 ? "0" : "") + m;
  const sStr = (s < 10 ? "0" : "") + s;
  if (h > 0) {
    const hStr = (h < 10 ? "0" : "") + h;
    return hStr + ":" + mStr + ":" + sStr;
  }
  return mStr + ":" + sStr;
}

video.addEventListener("timeupdate", () => {
  if (!video.duration) return;
  const pct = (video.currentTime / video.duration) * 100;
  scrubberProgress.style.width = pct + "%";
  scrubberThumb.style.left = pct + "%";
  timeCurrent.innerText = formatTime(video.currentTime);
  updateBuffer();
});

video.addEventListener("loadedmetadata", () => {
  timeDuration.innerText = formatTime(video.duration);
  if (pendingSeekTime > 0 && (!video.duration || pendingSeekTime < video.duration)) {
    try { video.currentTime = pendingSeekTime; } catch (_) {}
    pendingSeekTime = 0;
  }
  syncNativeTextTracks();
  renderActiveSubtitles(false);
});

video.addEventListener("seeked", () => {
  renderActiveSubtitles(false);
});

video.addEventListener("enterpictureinpicture", () => {
  isPiPActive = true;
  if (activeSubtitleTrack) activeSubtitleTrack.mode = "showing";
});

video.addEventListener("leavepictureinpicture", () => {
  isPiPActive = false;
  if (activeSubtitleTrack) activeSubtitleTrack.mode = "hidden";
  renderActiveSubtitles(false);
});

video.addEventListener("durationchange", () => {
  timeDuration.innerText = formatTime(video.duration);
});

video.addEventListener("progress", () => {
  updateBuffer();
});

function updateBuffer() {
  if (video.buffered.length > 0 && video.duration > 0) {
    let maxBuffered = 0;
    for (let i = 0; i < video.buffered.length; i++) {
      if (video.buffered.start(i) <= video.currentTime && video.currentTime <= video.buffered.end(i)) {
        maxBuffered = video.buffered.end(i);
        break;
      }
      if (video.buffered.end(i) > maxBuffered) {
        maxBuffered = video.buffered.end(i);
      }
    }
    const pct = Math.min(100, (maxBuffered / video.duration) * 100);
    scrubberBuffer.style.width = pct + "%";
  }
}

video.addEventListener("play", () => {
  iconPlay.style.display = "none";
  iconPause.style.display = "inline";
  if (currentMediaType === "audio") {
    audioEq.classList.add("playing");
  }
  resetFullscreenIdle();
});

video.addEventListener("pause", () => {
  iconPlay.style.display = "inline";
  iconPause.style.display = "none";
  audioEq.classList.remove("playing");
  resetFullscreenIdle();
});

video.addEventListener("ended", () => {
  iconPlay.style.display = "inline";
  iconPause.style.display = "none";
  audioEq.classList.remove("playing");
});

video.addEventListener("waiting", () => {
  bufferingOverlay.classList.add("active");
});

video.addEventListener("canplay", () => {
  bufferingOverlay.classList.remove("active");
});

video.addEventListener("playing", () => {
  bufferingOverlay.classList.remove("active");
});

video.addEventListener("click", () => {
  togglePlayPause();
});
video.addEventListener("dblclick", () => {
  toggleFullscreen();
});

function togglePlayPause() {
  if (video.paused || video.ended) {
    video.play().catch(() => {});
  } else {
    video.pause();
  }
}

function seekRelative(seconds) {
  if (!video.duration) return;
  video.currentTime = Math.max(0, Math.min(video.duration, video.currentTime + seconds));
}

function calculateScrubberPct(e) {
  const container = document.getElementById("scrubber-container");
  const rect = container.getBoundingClientRect();
  const clientX = e.touches ? e.touches[0].clientX : e.clientX;
  const pos = Math.max(0, Math.min(rect.width, clientX - rect.left));
  return { pct: pos / rect.width, x: pos };
}

function seekByScrubber(e) {
  if (!video.duration) return;
  const { pct } = calculateScrubberPct(e);
  video.currentTime = pct * video.duration;
}

const scrubberContainer = document.getElementById("scrubber-container");
scrubberContainer.addEventListener("mousedown", (e) => {
  if (!video.duration) return;
  isScrubbing = true;
  const { pct } = calculateScrubberPct(e);
  scrubTargetPct = pct;
  scrubberProgress.style.width = (pct * 100) + "%";
  scrubberThumb.style.left = (pct * 100) + "%";
  timeCurrent.innerText = formatTime(pct * video.duration);
});

scrubberContainer.addEventListener("touchstart", (e) => {
  if (!video.duration) return;
  isScrubbing = true;
  const { pct } = calculateScrubberPct(e);
  scrubTargetPct = pct;
}, { passive: true });

window.addEventListener("mousemove", (e) => {
  if (!isScrubbing || !video.duration) return;
  const { pct, x } = calculateScrubberPct(e);
  scrubTargetPct = pct;
  scrubberProgress.style.width = (pct * 100) + "%";
  scrubberThumb.style.left = (pct * 100) + "%";
  timeCurrent.innerText = formatTime(pct * video.duration);
  scrubberTooltip.innerText = formatTime(pct * video.duration);
  scrubberTooltip.style.left = x + "px";
  scrubberTooltip.style.display = "block";
});

window.addEventListener("touchmove", (e) => {
  if (!isScrubbing || !video.duration) return;
  const { pct } = calculateScrubberPct(e);
  scrubTargetPct = pct;
  scrubberProgress.style.width = (pct * 100) + "%";
  scrubberThumb.style.left = (pct * 100) + "%";
  timeCurrent.innerText = formatTime(pct * video.duration);
}, { passive: true });

window.addEventListener("mouseup", () => {
  if (isScrubbing && video.duration) {
    isScrubbing = false;
    video.currentTime = scrubTargetPct * video.duration;
  }
});

window.addEventListener("touchend", () => {
  if (isScrubbing && video.duration) {
    isScrubbing = false;
    video.currentTime = scrubTargetPct * video.duration;
  }
});

function handleScrubberHover(e) {
  if (!video.duration || isScrubbing) return;
  const { pct, x } = calculateScrubberPct(e);
  const hoverSec = pct * video.duration;
  scrubberTooltip.innerText = formatTime(hoverSec);
  scrubberTooltip.style.left = x + "px";
  scrubberTooltip.style.display = "block";
}

function hideScrubberHover() {
  if (!isScrubbing) {
    scrubberTooltip.style.display = "none";
  }
}

function changeVolume(val) {
  video.volume = val;
  video.muted = (val == 0);
  updateVolumeIcons();
}

function toggleMute() {
  video.muted = !video.muted;
  updateVolumeIcons();
  if (!video.muted && video.volume === 0) {
    video.volume = 0.5;
    volSlider.value = 0.5;
  }
}

function updateVolumeIcons() {
  if (video.muted || video.volume === 0) {
    iconVolHigh.style.display = "none";
    iconVolMute.style.display = "inline";
    volSlider.value = 0;
  } else {
    iconVolHigh.style.display = "inline";
    iconVolMute.style.display = "none";
    volSlider.value = video.volume;
  }
}

function cycleSpeed() {
  currentSpeedIdx = (currentSpeedIdx + 1) % speeds.length;
  const newSpeed = speeds[currentSpeedIdx];
  video.playbackRate = newSpeed;
  speedLabel.innerText = newSpeed.toFixed(1) + "x";
}

function toggleLoop() {
  video.loop = !video.loop;
  document.getElementById("btn-loop").classList.toggle("active", video.loop);
}

function togglePip() {
  if (document.pictureInPictureElement) {
    document.exitPictureInPicture().catch(() => {});
  } else if (document.pictureInPictureEnabled && video.requestPictureInPicture) {
    video.requestPictureInPicture().catch(() => {});
  }
}

function toggleFullscreen() {
  const box = document.querySelector(".media-player-box");
  if (!box) return;
  const nativeFs = !!(document.fullscreenElement || document.webkitFullscreenElement || document.mozFullScreenElement);
  if (!nativeFs && !isPseudoFullscreen) {
    if (box.requestFullscreen) {
      box.requestFullscreen().catch(() => {
        isPseudoFullscreen = true;
        onFullscreenChanged();
      });
    } else if (box.webkitRequestFullscreen) {
      try {
        box.webkitRequestFullscreen();
        setTimeout(() => {
          if (!(document.fullscreenElement || document.webkitFullscreenElement)) {
            isPseudoFullscreen = true;
            onFullscreenChanged();
          }
        }, 120);
      } catch (_) {
        isPseudoFullscreen = true;
        onFullscreenChanged();
      }
    } else if (video.webkitEnterFullscreen) {
      video.webkitEnterFullscreen();
    } else {
      isPseudoFullscreen = true;
      onFullscreenChanged();
    }
  } else {
    isPseudoFullscreen = false;
    if (document.exitFullscreen && document.fullscreenElement) {
      document.exitFullscreen().catch(() => onFullscreenChanged());
    } else if (document.webkitExitFullscreen && document.webkitFullscreenElement) {
      document.webkitExitFullscreen();
    } else if (document.mozCancelFullScreen && document.mozFullScreenElement) {
      document.mozCancelFullScreen();
    } else {
      onFullscreenChanged();
    }
  }
}

function onFullscreenChanged() {
  const box = document.querySelector(".media-player-box");
  const nativeFs = !!(document.fullscreenElement || document.webkitFullscreenElement || document.mozFullScreenElement);
  if (nativeFs) isPseudoFullscreen = false;
  const isFs = nativeFs || isPseudoFullscreen;
  if (box) box.classList.toggle("is-fullscreen", isFs);
  document.getElementById("icon-fs-enter").style.display = isFs ? "none" : "inline";
  document.getElementById("icon-fs-exit").style.display = isFs ? "inline" : "none";
  resetFullscreenIdle();
  renderActiveSubtitles(false);
}

document.addEventListener("fullscreenchange", onFullscreenChanged);
document.addEventListener("webkitfullscreenchange", onFullscreenChanged);
document.addEventListener("mozfullscreenchange", onFullscreenChanged);

const imageModal = document.getElementById("image-modal");
const imagePreviewElem = document.getElementById("image-preview-elem");
const imageTitle = document.getElementById("image-title");
const imageSize = document.getElementById("image-size");
const imageDownloadLink = document.getElementById("image-download-link");

function handleImageClick(elem, event) {
  if (event) event.preventDefault();
  const url = elem.getAttribute("data-url");
  const name = elem.getAttribute("data-name");
  const size = elem.getAttribute("data-size");
  openImagePreview(url, name, size);
}

function openImagePreview(url, name, size) {
  imageTitle.innerText = name;
  imageSize.innerText = size || "";
  imagePreviewElem.src = url;
  imageDownloadLink.onclick = function(e) {
    e.preventDefault();
    downloadFileWithProgress(url + "?download=1", name);
  };
  imageModal.classList.add("show");
}

function closeImagePreview() {
  imageModal.classList.remove("show");
  imagePreviewElem.removeAttribute("src");
}

window.addEventListener("keydown", (e) => {
  if (isMediaOpen) {
    if (e.key === "Escape") {
      if (isPseudoFullscreen) {
        isPseudoFullscreen = false;
        onFullscreenChanged();
      } else {
        closeMediaPlayer();
      }
      return;
    }
    if (e.target && (e.target.tagName === "INPUT" || e.target.tagName === "TEXTAREA")) {
      return;
    }
    if (e.code === "Space") {
      e.preventDefault();
      togglePlayPause();
    } else if (e.code === "ArrowLeft") {
      e.preventDefault();
      seekRelative(-10);
    } else if (e.code === "ArrowRight") {
      e.preventDefault();
      seekRelative(10);
    } else if (e.code === "ArrowUp") {
      e.preventDefault();
      video.volume = Math.min(1, video.volume + 0.1);
      updateVolumeIcons();
    } else if (e.code === "ArrowDown") {
      e.preventDefault();
      video.volume = Math.max(0, video.volume - 0.1);
      updateVolumeIcons();
    } else if (e.code === "KeyM") {
      toggleMute();
    } else if (e.code === "KeyF") {
      toggleFullscreen();
    } else if (e.code === "KeyC") {
      toggleSubtitleMenu(e);
    }
    return;
  }

  if (imageModal && imageModal.classList.contains("show") && e.key === "Escape") {
    closeImagePreview();
    return;
  }

  if (e.key === "Escape") {
    hideMkdirModal();
  }
});

// Initialize Sidebar Resizer, Transfer Persistence & Standalone Player Mode
if (mediaModal && mediaModal.getAttribute("data-standalone") === "1") {
  const spUrl = mediaModal.getAttribute("data-autoplay-url");
  const spName = mediaModal.getAttribute("data-autoplay-name") || "Media";
  const spType = mediaModal.getAttribute("data-autoplay-type") || "video";
  const spSize = mediaModal.getAttribute("data-autoplay-size") || "";
  const spTime = parseInt(mediaModal.getAttribute("data-autoplay-time") || "0", 10) || 0;
  const spSub = parseInt(mediaModal.getAttribute("data-autoplay-sub") || "-1", 10);
  document.title = "GoShare Player \u2014 " + spName;
  openMediaPlayer(spUrl, spName, spType, spSize, spTime, isNaN(spSub) ? -1 : spSub);
} else {
  initSidebarResizer();
  loadTransfers();
  updateSortIndicators();
}
window.addEventListener("popstate", () => {
  loadDirectory(window.location.pathname, false);
});
