package asso.gestion.mail;

import asso.gestion.dto.MemberMatrixDto;
import org.junit.jupiter.api.Test;

import java.time.LocalDate;
import java.util.List;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.assertEquals;

/** Récapitulatif par e-mail, rubrique « Présences » : qui est compté. */
class AttendanceLinesTests {

    @Test
    void aDeactivatedMemberIsNotCountedAmongTheAnswersAwaited() {
        LocalDate today = LocalDate.of(2026, 3, 2);
        var event = new MemberMatrixDto.EventColumnDto(7L, "Loto", today.plusDays(10).toString(), null, null);
        var rows = List.of(
                new MemberMatrixDto.MemberRowDto(1L, "Alix", "MEMBRE", 1, false, Map.of(7L, "Présent"), 1L),
                new MemberMatrixDto.MemberRowDto(2L, "Bertille", "MEMBRE", 2, false, Map.of(), 2L),
                // Désactivés : ni l'une, présente avant son départ, ni l'autre, qui ne répondra plus
                new MemberMatrixDto.MemberRowDto(3L, "Camille", "MEMBRE", 3, true, Map.of(7L, "Présent"), 3L),
                new MemberMatrixDto.MemberRowDto(4L, "Daphné", "MEMBRE", 4, true, Map.of(), 4L),
                new MemberMatrixDto.MemberRowDto(5L, "Renfort", "BENEVOLE", 5, false, Map.of(7L, "Présent"), 5L));
        var matrix = new MemberMatrixDto(List.of(event), rows, Map.of(7L, 1), Map.of(7L, 2));

        var line = MailDigestService.attendanceLines(matrix, "Alix", today).get(0);
        assertEquals(1, line.present());
        assertEquals(1, line.unknown(), "seule la membre active qui n'a pas répondu est attendue");
        assertEquals(0, line.absent() + line.maybe());
        assertEquals("Présent", line.mine());
    }
}
