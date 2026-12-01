package com.medicore.hms.radiology;

import org.springframework.stereotype.Component;

import java.math.BigInteger;
import java.util.UUID;

/** Port to the picture archive (PACS). A real adapter would register the study over DICOM. */
interface ImagingArchive {

    /** Registers a performed study and returns its study instance UID. */
    String register(String accessionNumber);

    /** Stores nothing: it only hands out an identifier in the DICOM "2.25.<uuid>" form. */
    @Component
    class Mock implements ImagingArchive {
        @Override
        public String register(String accessionNumber) {
            return "2.25." + new BigInteger(UUID.randomUUID().toString().replace("-", ""), 16);
        }
    }
}
