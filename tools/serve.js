// Kleiner Testserver: zeigt den Ordner "web" unter http://localhost:8080
const http=require('http'),fs=require('fs'),path=require('path');
const root=path.join(__dirname,'..','web');
const types={'.html':'text/html; charset=utf-8','.js':'text/javascript','.json':'application/json','.png':'image/png','.svg':'image/svg+xml','.webmanifest':'application/manifest+json'};
http.createServer((req,res)=>{
  let p=decodeURIComponent(req.url.split('?')[0]);if(p.endsWith('/'))p+='index.html';
  const f=path.join(root,path.normalize(p));
  if(!f.startsWith(root))return res.writeHead(403).end();
  fs.readFile(f,(e,d)=>{if(e)return res.writeHead(404).end('nicht gefunden');res.writeHead(200,{'Content-Type':types[path.extname(f)]||'application/octet-stream','Cache-Control':'no-store'});res.end(d)});
}).listen(8080,()=>console.log('Pfandkönig läuft auf http://localhost:8080'));
