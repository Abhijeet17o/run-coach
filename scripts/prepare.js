// copies the web app into www/ so Capacitor can bundle it into the Android app
const fs=require("fs"),path=require("path");
const files=["index.html","firebase-config.js","icon.svg","icon-192.png","icon-512.png","apple-touch-icon.png"];
fs.rmSync("www",{recursive:true,force:true});fs.mkdirSync("www");
for(const f of files)fs.copyFileSync(f,path.join("www",f));
console.log("copied",files.length,"files to www/");
