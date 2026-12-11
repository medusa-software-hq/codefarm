// Bundles the mock build (dist-mock/) into a Worker that serves it: dist-prototype/worker.js.
import { mkdirSync, readdirSync, readFileSync, writeFileSync } from 'node:fs';
import { extname, join, relative } from 'node:path';

const root = new URL('..', import.meta.url).pathname;
const source = join(root, 'dist-mock');
const target = join(root, 'dist-prototype');

const types = {
  '.html': 'text/html; charset=utf-8',
  '.js': 'text/javascript; charset=utf-8',
  '.css': 'text/css; charset=utf-8',
  '.svg': 'image/svg+xml',
  '.json': 'application/json',
};

const filesIn = (directory) =>
  readdirSync(directory, { withFileTypes: true }).flatMap((entry) =>
    entry.isDirectory() ? filesIn(join(directory, entry.name)) : [join(directory, entry.name)],
  );

const files = Object.fromEntries(
  filesIn(source).map((path) => {
    const type = types[extname(path)];
    if (type === undefined) throw new Error(`No content type for ${path}`);
    return [`/${relative(source, path)}`, { type, body: readFileSync(path, 'utf8') }];
  }),
);

const worker = `const files = ${JSON.stringify(files)};

export default {
  fetch(request) {
    const path = new URL(request.url).pathname;
    // A single-page application: paths it has no file for are routes in index.html
    const file = files[path] ?? files['/index.html'];
    const immutable = path.startsWith('/assets/');
    return new Response(file.body, {
      headers: {
        'Content-Type': file.type,
        'Cache-Control': immutable ? 'public, max-age=31536000, immutable' : 'no-cache',
      },
    });
  },
};
`;

mkdirSync(target, { recursive: true });
writeFileSync(join(target, 'worker.js'), worker);
console.log(`Bundled ${Object.keys(files).length} files into dist-prototype/worker.js`);
