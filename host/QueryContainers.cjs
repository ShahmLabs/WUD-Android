/**
 * Summary: Query WUD inventory or request a managed container action.
 * Description: Validate the selected container and update before invoking WUD.
 * Name: QueryContainers.cjs
 * Component: WUD Mobile
 * Maintainer: HomeLab
 * Execution: Node.js inside WUD, embedded by the Rust host
 * Trigger: Mobile status, scan or update request
 * Parameters: Operation, container ID and expected remote value
 * Dependencies: WUD local API and Node.js fetch
 * Permissions: WUD API access inside the container
 * Inputs: Host arguments and container authentication environment
 * Outputs: JSON inventory or action result on stdout
 * Logging: Only the result is written to stdout
 * ExitCodes: 0 on success, 1 on error
 * SideEffects: Can trigger a scan or managed update
 * Recovery: Refresh inventory and check WUD history before retrying an action.
 * Example: Request status through the mobile host.
 */
// Runs inside WUD. Keep Docker credentials, raw labels and trigger configuration on the PC.
const [operation, id, expected] = process.argv.slice(1);
const user = process.env.WUD_AUTH_ADMIN_USER;
const password = process.env.WUD_AUTH_ADMIN_PASSWORD;
async function request(path, method = 'GET') {
    const response = await fetch('http://127.0.0.1:10432/api/containers' + path, {
        method, redirect: 'error',
        headers: { Authorization: 'Basic ' + Buffer.from(user + ':' + password).toString('base64') },
        signal: AbortSignal.timeout(method === 'GET' ? 4500 : 3600000)
    });
    if (!response.ok) throw new Error('WUD request failed');
    return response.json();
}
function text(value) {
    return typeof value === 'string' ? value.slice(0, 180) : '';
}
async function managed(id) {
    const routes = await request('/' + id + '/triggers');
    const ids = routes.map(t => t.id).filter(id => /^command\.(indexers|media|libraries|downloads|webui)$/.test(id));
    return ids.length === 1 ? ids[0].slice(8) : '';
}
async function run() {
    if (!user || !password) throw new Error('WUD authentication unavailable');
    const rows = await request('');
    if (!Array.isArray(rows) || rows.length > 512) throw new Error('Invalid inventory');
    if (operation !== 'status') {
        if (!/^[a-f0-9]{64}$/.test(id)) throw new Error('Invalid container');
        const row = rows.find(c => c.id === id);
        if (!row) throw new Error('Container replaced');
        if (operation === 'scan') {
            await request('/' + id + '/watch', 'POST');
            return {message: 'Scan complete'};
        }
        const trigger = await managed(id);
        if (operation !== 'update' || !row.updateAvailable || row.isSnoozed || row.isCoolingDown ||
            row.updateKind?.remoteValue !== expected || !trigger) {
            throw new Error('Candidate unavailable');
        }
        await request('/' + id + '/triggers/command/' + trigger, 'POST');
        return {message: 'Update verified'};
    }
    const containers = [];
    for (const c of rows.sort((a,b) => a.name.localeCompare(b.name))) {
        if (!/^[a-f0-9]{64}$/.test(c.id)) continue;
        const local = c.image?.tag?.value === 'local';
        const update = !local && Boolean(c.updateAvailable);
        containers.push({
            id: c.id, name: text(c.name), image: text(c.image?.name), status: text(c.status),
            stack: text(c.stack), registry: text(c.image?.registry?.name),
            current: text(c.updateKind?.localValue || c.image?.tag?.value),
            remote: update ? text(c.updateKind?.remoteValue) : '',
            kind: text(c.updateKind?.semverDiff || c.updateKind?.kind),
            local, update, error: !local && Boolean(c.error), snoozed: !!c.isSnoozed, cooling: !!c.isCoolingDown,
            trigger: local ? '' : await managed(c.id)
        });
    }
    return {containers, ready:true};
}
run().then(result => console.log(JSON.stringify(result))).catch(() => {process.exitCode = 1;});
