"""Intercambio documental acotado al perfil PL260. No genera geometría."""
from datetime import datetime, timezone
from io import BytesIO
from uuid import NAMESPACE_URL, uuid5
from xml.etree import ElementTree as ET
from zipfile import ZipFile, ZIP_DEFLATED

from .bim import SCHEMA, required_properties


def global_id(key):
    # IFC-GUID: entero de 128 bits en 22 dígitos del alfabeto de buildingSMART.
    n = uuid5(NAMESPACE_URL, "PL260/" + key).int
    alphabet = "0123456789ABCDEFGHIJKLMNOPQRSTUVWXYZabcdefghijklmnopqrstuvwxyz_$"
    return "".join(alphabet[(n >> shift) & 63] for shift in range(126, -1, -6))


def quoted(value):
    """Cadena STEP con Unicode UTF-16BE y sin delimitadores inyectables."""
    value = str(value)
    if all(" " <= c <= "~" and c != "\\" for c in value):
        return "'" + value.replace("'", "''") + "'"
    return "'\\X2\\" + value.encode("utf-16-be").hex().upper() + "\\X0\\'"


def make_ifc(approved, source):
    if not approved:
        raise ValueError("No hay aprobaciones")
    now = datetime.now(timezone.utc).strftime("%Y-%m-%dT%H:%M:%S")
    records = []

    def add(name, *args):
        ref = "#" + str(len(records) + 1)
        records.append(f"{ref}={name}({','.join(args)});")
        return ref

    def gid(key):
        return quoted(global_id(key))

    def collection(items):
        return "(" + ",".join(items) + ")"

    unit = add("IFCSIUNIT", "*", ".LENGTHUNIT.", "$", ".METRE.")
    units = add("IFCUNITASSIGNMENT", collection([unit]))
    project = add("IFCPROJECT", gid("project"), "$", quoted("PL260"), "$", "$", "$", "$", "$", units)
    document = add("IFCDOCUMENTREFERENCE", "$", quoted(source["sha256"]),
                   quoted(source["title"]["drawing_number"]), "$", "$")
    assignments = {}
    products = []
    for approval in approved:
        proposal = approval["proposal"]
        asset = approval["asset_id"]
        label = proposal["PL260_PID"]["SourceTag"]
        type_key = source["sha256"] + "/" + str(source["page"]) + "/" + label
        product = add("IFCVALVE", quoted(approval["global_id"]), "$", quoted(asset),
                      "$", "$", "$", "$", quoted(asset), "$")
        products.append(product)
        assignments.setdefault(type_key, (proposal, []))[1].append(product)
        properties = []
        values = {**proposal["PL260_PID"], "EvidenceId": approval["evidence_id"],
                  "Reviewer": approval["reviewer"], "SourceSHA256": source["sha256"]}
        for name, value in sorted(values.items()):
            data_type = required_properties().get(name, "IFCTEXT")
            if data_type not in ("IFCIDENTIFIER", "IFCLABEL", "IFCTEXT"):
                raise ValueError("Tipo IDS no implementado")
            properties.append(add("IFCPROPERTYSINGLEVALUE", quoted(name), "$",
                                  f"{data_type}({quoted(value)})", "$"))
        pset = add("IFCPROPERTYSET", gid("properties/" + asset), "$", quoted("PL260_PID"),
                   "$", collection(properties))
        add("IFCRELDEFINESBYPROPERTIES", gid("defines/" + asset), "$", "$", "$",
            collection([product]), pset)

    for key, (proposal, members) in assignments.items():
        props = []
        for name, value in sorted(proposal["Pset_ValveTypeCommon"].items()):
            props.append(add("IFCPROPERTYENUMERATEDVALUE", quoted(name), "$",
                             "(IFCLABEL(" + quoted(value) + "))", "$"))
        psets = "$"
        if props:
            common = add("IFCPROPERTYSET", gid("common/" + key), "$",
                         quoted("Pset_ValveTypeCommon"), "$", collection(props))
            psets = collection([common])
        predefined = proposal["proposed_type_predefined_type"]
        if predefined not in ("CHECK", "ISOLATING", "PRESSURERELIEF", "NOTDEFINED"):
            raise ValueError("Tipo de válvula fuera del perfil PL260")
        valve_type = add("IFCVALVETYPE", gid("type/" + key), "$",
                         quoted(proposal["PL260_PID"]["SourceTag"]), "$", "$", psets,
                         "$", "$", "$", "." + predefined + ".")
        add("IFCRELDEFINESBYTYPE", gid("typed/" + key), "$", "$", "$",
            collection(members), valve_type)
    add("IFCRELASSOCIATESDOCUMENT", gid("document/" + source["page_id"]), "$", "$", "$",
        collection([project, *products]), document)
    header = ["ISO-10303-21;", "HEADER;", "FILE_DESCRIPTION(('PL260 PID inventory'),'2;1');",
              f"FILE_NAME('PL260.ifc','{now}',('PL260'),('PL260'),'Planos API','Planos API','');",
              f"FILE_SCHEMA(('{SCHEMA}'));", "ENDSEC;", "DATA;"]
    return "\n".join(header + records + ["ENDSEC;", "END-ISO-10303-21;", ""]).encode("ascii")


def make_bcf(issues, snapshot):
    """Un tema por hallazgo, con capturas 2D sin inventar una cámara 3D."""
    data = BytesIO()
    with ZipFile(data, "w", ZIP_DEFLATED) as z:
        z.writestr("bcf.version", '<Version VersionId="2.1"><DetailedVersion>2.1</DetailedVersion></Version>')
        for issue in issues:
            guid = str(uuid5(NAMESPACE_URL, "PL260/finding/" + issue["id"]))
            markup = ET.Element("Markup")
            informative = issue.get("requires_confirmation") is False
            topic = ET.SubElement(markup, "Topic", Guid=guid, TopicType="Issue",
                                  TopicStatus="Closed" if informative else "Open")
            ET.SubElement(topic, "Title").text = f"Hoja {issue['page']} - {issue['rule']}"
            ET.SubElement(topic, "CreationDate").text = issue["created"]
            ET.SubElement(topic, "CreationAuthor").text = "Planos API"
            description = issue.get("reason", "") + "\nEvidencias: " + ", ".join(issue["evidence_ids"])
            if issue.get("origin"):
                description = ("Discrepancia del plano. Confirmar con el responsable.\n"
                               if issue["origin"] == "drawing" else
                               "Lectura resuelta por Opus. Informativo.\n" if informative
                               else "Lectura por revisar.\n") + description
            if issue.get("resolution"):
                description += "\n" + issue["resolution"]
            ET.SubElement(topic, "Description").text = "".join(
                c for c in description if c >= " " or c in "\n\t\r")
            for i, ref in enumerate(issue["evidence_ids"]):
                png = snapshot(ref)
                if not png:
                    continue
                view = ET.SubElement(markup, "Viewpoints", Guid=str(uuid5(NAMESPACE_URL, guid + ref)))
                filename = f"snapshot-{i}.png"
                ET.SubElement(view, "Snapshot").text = filename
                z.writestr(guid + "/" + filename, png)
            z.writestr(guid + "/markup.bcf", ET.tostring(markup, encoding="utf-8", xml_declaration=True))
    return data.getvalue()
