"""Diagnóstico manual de conectividad. No abre PDF ni genera mensajes."""
import socket
import ssl

from anthropic import Anthropic, APIConnectionError, APIStatusError, APITimeoutError

from . import config


def connection_error(exc):
    seen = set()
    while exc is not None and id(exc) not in seen:
        seen.add(id(exc))
        if getattr(exc, "winerror", None) == 10013:
            return "red_denegada_10013"
        if isinstance(exc, socket.gaierror):
            return "dns"
        if isinstance(exc, ssl.SSLError):
            return "tls"
        exc = exc.__cause__ or exc.__context__
    return "conexion_fallida"


def error_code(exc):
    if isinstance(exc, APITimeoutError):
        return "tiempo_agotado"
    if isinstance(exc, APIConnectionError):
        return connection_error(exc)
    if isinstance(exc, APIStatusError):
        return f"anthropic_http_{exc.status_code}"
    return type(exc).__name__


def main():
    if not config.CLAUDE_KEY:
        print("Falta ANTHROPIC_API_KEY en .env o en el entorno.")
        return 1
    messages = {
        "red_denegada_10013": "Windows denegó la conexión. Revisa la política de red del entorno.",
        "dns": "No se pudo resolver el servidor. Revisa DNS y proxy.",
        "tls": "Falló la verificación TLS. Revisa el certificado y el proxy autorizado.",
        "tiempo_agotado": "Se agotó el tiempo de conexión con Anthropic.",
        "conexion_fallida": "No se pudo conectar con Anthropic. Revisa la red y el proxy.",
        "anthropic_http_401": "Anthropic rechazó la autenticación. Revisa la clave activa.",
        "anthropic_http_403": "Acceso denegado por el servicio. Revisa los permisos de la cuenta.",
        "anthropic_http_404": "Modelo no encontrado o no disponible para esta cuenta.",
        "anthropic_http_429": "Se alcanzó un límite de solicitudes. Reintenta más tarde.",
    }
    with Anthropic(api_key=config.CLAUDE_KEY, base_url="https://api.anthropic.com",
                   timeout=10, max_retries=0) as client:
        for role, model in [("Lectura visual", config.EXTRACT)]:
            try:
                client.models.retrieve(model)
            except Exception as exc:
                code = error_code(exc)
                print(role, code, messages.get(code, "No se pudo consultar el modelo."))
                return 2
            print(role, "OK")
    print("La API respondió a las consultas de modelos. No se enviaron planos ni mensajes.")
    return 0


if __name__ == "__main__":
    raise SystemExit(main())
