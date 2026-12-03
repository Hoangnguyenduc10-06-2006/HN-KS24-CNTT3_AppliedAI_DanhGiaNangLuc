package vn.rikkei.libra;

import static org.assertj.core.api.Assertions.assertThat;
import static org.hamcrest.Matchers.hasSize;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import java.time.LocalDate;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.autoconfigure.web.servlet.AutoConfigureMockMvc;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.http.MediaType;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.MvcResult;
import org.springframework.transaction.annotation.Transactional;
import vn.rikkei.libra.book.Book;
import vn.rikkei.libra.book.BookRepository;
import vn.rikkei.libra.loan.Loan;
import vn.rikkei.libra.loan.LoanRepository;

@SpringBootTest
@AutoConfigureMockMvc
@Transactional
class BookAndLoanFeatureTest {

    @Autowired
    private MockMvc mvc;

    @Autowired
    private ObjectMapper objectMapper;

    @Autowired
    private BookRepository bookRepository;

    @Autowired
    private LoanRepository loanRepository;

    @Test
    void b1_timKiemTheoTenSachVaTacGiaKhongPhanBietHoaThuong() throws Exception {
        mvc.perform(get("/api/books").param("keyword", "holmes"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.content", hasSize(1)))
                .andExpect(jsonPath("$.content[0].title").value("Sherlock Holmes Toàn Tập"));

        mvc.perform(get("/api/books").param("keyword", "hawking"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.content", hasSize(2)))
                .andExpect(jsonPath("$.content[0].author").value("Stephen Hawking"))
                .andExpect(jsonPath("$.content[1].author").value("Stephen Hawking"));

        mvc.perform(get("/api/books").param("keyword", "mắt biếc"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.content", hasSize(1)))
                .andExpect(jsonPath("$.content[0].title").value("Mắt Biếc"));
    }

    @Test
    void b2_muonSachHanTraBangNgayMuonCong14Ngay() throws Exception {
        LocalDate today = LocalDate.now();
        int copiesBefore = bookRepository.findById(1L).orElseThrow().getAvailableCopies();

        mvc.perform(post("/api/loans")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"bookId\": 1, \"readerEmail\": \"test.reader@example.com\"}"))
                .andExpect(status().isCreated())
                .andExpect(jsonPath("$.borrowedAt").value(today.toString()))
                .andExpect(jsonPath("$.dueDate").value(today.plusDays(14).toString()))
                .andExpect(jsonPath("$.renewCount").value(0));

        int copiesAfter = bookRepository.findById(1L).orElseThrow().getAvailableCopies();
        assertThat(copiesAfter).isEqualTo(copiesBefore - 1);
    }

    @Test
    void b3_traSachLamTangSoBanConLen1() throws Exception {
        int copiesBefore = bookRepository.findById(1L).orElseThrow().getAvailableCopies();

        mvc.perform(post("/api/loans/1/return"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.returnedAt").value(LocalDate.now().toString()));

        mvc.perform(get("/api/books/1"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.availableCopies").value(copiesBefore + 1));

        mvc.perform(post("/api/loans/1/return"))
                .andExpect(status().isConflict())
                .andExpect(jsonPath("$.error").value("ALREADY_RETURNED"));
    }

    @Test
    void giaHanThanhCong2LanVaBiChanOLanThu3() throws Exception {
        Loan loan1 = loanRepository.findById(1L).orElseThrow();
        LocalDate originalDue = loan1.getDueDate();

        mvc.perform(post("/api/loans/1/renew"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.dueDate").value(originalDue.plusDays(7).toString()))
                .andExpect(jsonPath("$.renewCount").value(1));

        mvc.perform(post("/api/loans/1/renew"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.dueDate").value(originalDue.plusDays(14).toString()))
                .andExpect(jsonPath("$.renewCount").value(2));

        mvc.perform(post("/api/loans/1/renew"))
                .andExpect(status().isConflict())
                .andExpect(jsonPath("$.status").value(409))
                .andExpect(jsonPath("$.error").value("RENEW_LIMIT"));
    }

    @Test
    void giaHanVoiHanTraDungHomNayVanDuocPhep() throws Exception {
        LocalDate today = LocalDate.now();
        Book book = bookRepository.findById(3L).orElseThrow();
        Loan dueTodayLoan = new Loan();
        dueTodayLoan.setBook(book);
        dueTodayLoan.setReaderEmail("today.reader@example.com");
        dueTodayLoan.setBorrowedAt(today.minusDays(14));
        dueTodayLoan.setDueDate(today);
        dueTodayLoan.setRenewCount(0);
        Loan saved = loanRepository.saveAndFlush(dueTodayLoan);

        mvc.perform(post("/api/loans/{id}/renew", saved.getId()))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.dueDate").value(today.plusDays(7).toString()))
                .andExpect(jsonPath("$.renewCount").value(1));
    }

    @Test
    void giaHanKiemTraDungMaLoiVaThuTuUuTien() throws Exception {
        // Không tồn tại -> 404 NOT_FOUND
        mvc.perform(post("/api/loans/99999/renew"))
                .andExpect(status().isNotFound())
                .andExpect(jsonPath("$.error").value("NOT_FOUND"));

        // Đã trả (id=3, cũng quá hạn) -> 409 ALREADY_RETURNED
        mvc.perform(post("/api/loans/3/renew"))
                .andExpect(status().isConflict())
                .andExpect(jsonPath("$.error").value("ALREADY_RETURNED"));

        // Đã quá hạn (id=2) -> 409 OVERDUE
        mvc.perform(post("/api/loans/2/renew"))
                .andExpect(status().isConflict())
                .andExpect(jsonPath("$.error").value("OVERDUE"));

        // Quá hạn VÀ đã gia hạn 2 lần -> ưu tiên kiểm tra OVERDUE trước RENEW_LIMIT
        Loan loan2 = loanRepository.findById(2L).orElseThrow();
        loan2.setRenewCount(2);
        loanRepository.saveAndFlush(loan2);

        mvc.perform(post("/api/loans/2/renew"))
                .andExpect(status().isConflict())
                .andExpect(jsonPath("$.error").value("OVERDUE"));
    }

    @Test
    void luotMuonCuaBanDocSapXepLocTrangThaiVaTinhPhiTreHan() throws Exception {
        // an.nguyen@example.com có loan 2 (OVERDUE, 6 ngày -> 30.000đ) trước loan 1 (ACTIVE, 0đ)
        mvc.perform(get("/api/readers/an.nguyen@example.com/loans"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$", hasSize(2)))
                .andExpect(jsonPath("$[0].id").value(2))
                .andExpect(jsonPath("$[0].bookId").value(2))
                .andExpect(jsonPath("$[0].bookTitle").value("Sherlock Holmes Toàn Tập"))
                .andExpect(jsonPath("$[0].status").value("OVERDUE"))
                .andExpect(jsonPath("$[0].overdueDays").value(6))
                .andExpect(jsonPath("$[0].lateFee").value(30000))
                .andExpect(jsonPath("$[1].id").value(1))
                .andExpect(jsonPath("$[1].status").value("ACTIVE"))
                .andExpect(jsonPath("$[1].overdueDays").value(0))
                .andExpect(jsonPath("$[1].lateFee").value(0));

        // Lọc theo OVERDUE
        mvc.perform(get("/api/readers/an.nguyen@example.com/loans").param("status", "OVERDUE"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$", hasSize(1)))
                .andExpect(jsonPath("$[0].id").value(2));

        // Lọc theo RETURNED của binh.tran@example.com (trả muộn 4 ngày -> 20.000đ)
        mvc.perform(get("/api/readers/binh.tran@example.com/loans").param("status", "RETURNED"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$", hasSize(1)))
                .andExpect(jsonPath("$[0].id").value(3))
                .andExpect(jsonPath("$[0].status").value("RETURNED"))
                .andExpect(jsonPath("$[0].overdueDays").value(4))
                .andExpect(jsonPath("$[0].lateFee").value(20000));

        // Status lạ -> 400 BAD_REQUEST
        mvc.perform(get("/api/readers/an.nguyen@example.com/loans").param("status", "INVALID"))
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.error").value("BAD_REQUEST"));

        // Bạn đọc chưa mượn lần nào -> 200 []
        mvc.perform(get("/api/readers/chua.muon@example.com/loans"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$", hasSize(0)));
    }

    @Test
    void phiTreHanTruongHopTraSomVaHanHomNay() throws Exception {
        LocalDate today = LocalDate.now();
        Book book = bookRepository.findById(5L).orElseThrow();

        // Trả sớm -> RETURNED, overdueDays = 0, lateFee = 0
        Loan earlyReturn = new Loan();
        earlyReturn.setBook(book);
        earlyReturn.setReaderEmail("edge.case@example.com");
        earlyReturn.setBorrowedAt(today.minusDays(10));
        earlyReturn.setDueDate(today.plusDays(4));
        earlyReturn.setReturnedAt(today.minusDays(1));
        earlyReturn.setRenewCount(0);
        loanRepository.saveAndFlush(earlyReturn);

        // Hạn đúng hôm nay, chưa trả -> ACTIVE, overdueDays = 0, lateFee = 0
        Loan dueToday = new Loan();
        dueToday.setBook(book);
        dueToday.setReaderEmail("edge.case@example.com");
        dueToday.setBorrowedAt(today.minusDays(14));
        dueToday.setDueDate(today);
        dueToday.setReturnedAt(null);
        dueToday.setRenewCount(0);
        loanRepository.saveAndFlush(dueToday);

        MvcResult result = mvc.perform(get("/api/readers/edge.case@example.com/loans"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$", hasSize(2)))
                .andReturn();

        JsonNode arr = objectMapper.readTree(result.getResponse().getContentAsString());
        // dueToday (today) sắp trước earlyReturn (today + 4)
        assertThat(arr.get(0).get("status").asText()).isEqualTo("ACTIVE");
        assertThat(arr.get(0).get("overdueDays").asLong()).isZero();
        assertThat(arr.get(0).get("lateFee").asLong()).isZero();

        assertThat(arr.get(1).get("status").asText()).isEqualTo("RETURNED");
        assertThat(arr.get(1).get("overdueDays").asLong()).isZero();
        assertThat(arr.get(1).get("lateFee").asLong()).isZero();
    }
}
