package com.goblinengine.comic

import org.junit.Assert.*
import org.junit.Test

class ComicInfoMetadataTest {
    @Test fun readsComicInfoWithoutInventingIdentity() {
        val metadata = ComicInfoMetadata.parse("""
            <ComicInfo>
              <Title>Books of Doom</Title><Series>Books of Doom</Series><Number>1.A</Number>
              <Volume>2</Volume><Year>2005</Year><Publisher>Marvel</Publisher>
              <Imprint>Marvel Knights</Imprint><Writer>Ed Brubaker</Writer>
              <Characters>Doctor Doom, Valeria, Doctor Doom</Characters><PageCount>24</PageCount>
            </ComicInfo>
        """.trimIndent().toByteArray())
        assertEquals("1.A", metadata.issueNumber)
        assertEquals(2, metadata.volume)
        assertEquals(2005, metadata.year)
        assertEquals("Marvel", metadata.publisher)
        assertEquals(listOf("Doctor Doom", "Valeria"), metadata.characters)
        assertEquals(24, metadata.declaredPages)
    }

    @Test fun unknownAndInvalidNumericFieldsAreNotGuessed() {
        val metadata = ComicInfoMetadata.parse(
            "<ComicInfo><Year>-1</Year><Volume>-1</Volume><PageCount>999999</PageCount></ComicInfo>".toByteArray())
        assertNull(metadata.year)
        assertNull(metadata.volume)
        assertNull(metadata.declaredPages)
        assertEquals("", metadata.issueNumber)
    }

    @Test fun unsafeOrAmbiguousXmlIsRejected() {
        for (xml in listOf(
            "<NotComicInfo/>",
            "<ComicInfo><Series>A</Series><Series>B</Series></ComicInfo>",
            "<!DOCTYPE ComicInfo [<!ENTITY x SYSTEM 'file:///etc/passwd'>]><ComicInfo><Title>&x;</Title></ComicInfo>"
        )) assertTrue(runCatching { ComicInfoMetadata.parse(xml.toByteArray()) }.isFailure)
    }
}
