const target = process.env.DAYORA_API_PROXY_TARGET || 'http://127.0.0.1:8080';
module.exports = {
  '/api': { target, changeOrigin: true },
  '/actuator': { target, changeOrigin: true },
};
