package io.jadxdroid;

import org.w3c.dom.Document;
import org.xml.sax.InputSource;

import java.io.InputStream;
import java.io.StringReader;

import javax.xml.parsers.DocumentBuilder;
import javax.xml.parsers.DocumentBuilderFactory;

import jadx.api.security.JadxSecurityFlag;
import jadx.api.security.impl.JadxSecurity;

/** Android's XML factory rejects the Xerces hardening flags used by jadx, so external entities are blocked by a resolver. */
public class AndroidSecurity extends JadxSecurity {
    public AndroidSecurity() {
        super(JadxSecurityFlag.all());
    }

    @Override
    public Document parseXml(InputStream in) {
        try {
            DocumentBuilder b = DocumentBuilderFactory.newInstance().newDocumentBuilder();
            b.setEntityResolver((pub, sys) -> new InputSource(new StringReader("")));
            return b.parse(in);
        } catch (Exception e) {
            throw new RuntimeException("Failed to parse xml", e);
        }
    }
}
